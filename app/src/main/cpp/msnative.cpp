// MusicStudio: strato nativo.
// - decodifica audio con FFmpeg (letta direttamente dal descrittore del file, senza percorsi)
// - codifica MP3 con LAME e FLAC con libFLAC
// - tag con TagLib scritti sul posto tramite il descrittore (niente copia del file)
// - impronta audio con Chromaprint
#include <jni.h>
#include <android/log.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/stat.h>
#include <cerrno>
#include <cstring>
#include <string>
#include <vector>

extern "C" {
#include <libavformat/avformat.h>
#include <libavcodec/avcodec.h>
#include <libswresample/swresample.h>
#include <libavutil/channel_layout.h>
#include <libavutil/opt.h>
#include <libavutil/avutil.h>
}
#include <lame/lame.h>
#include <FLAC/stream_encoder.h>
#include <chromaprint.h>
#include <taglib/fileref.h>
#include <taglib/tiostream.h>
#include <taglib/tpropertymap.h>
#include <taglib/tstringlist.h>
#include <taglib/tvariant.h>
#include <taglib/taglib.h>

#define TAG "msnative"
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

static std::string jstr(JNIEnv* env, jstring s) {
    if (!s) return std::string();
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string r(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return r;
}

// ---------------------------------------------------------------- lettura completa / scrittura completa
static bool preadAll(int fd, char* buf, size_t len, off64_t off) {
    while (len > 0) {
        ssize_t n = pread64(fd, buf, len, off);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        buf += n; len -= (size_t) n; off += n;
    }
    return true;
}

static bool pwriteAll(int fd, const char* buf, size_t len, off64_t off) {
    while (len > 0) {
        ssize_t n = pwrite64(fd, buf, len, off);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        buf += n; len -= (size_t) n; off += n;
    }
    return true;
}

// ================================================================= FFmpeg: decodifica
struct FdIO { int fd; };

static int io_read(void* op, uint8_t* buf, int size) {
    FdIO* io = (FdIO*) op;
    ssize_t n;
    do { n = read(io->fd, buf, size); } while (n < 0 && errno == EINTR);
    if (n == 0) return AVERROR_EOF;
    if (n < 0) return AVERROR(errno);
    return (int) n;
}

static int64_t io_seek(void* op, int64_t off, int whence) {
    FdIO* io = (FdIO*) op;
    if (whence == AVSEEK_SIZE) {
        struct stat st;
        return fstat(io->fd, &st) == 0 ? (int64_t) st.st_size : -1;
    }
    whence &= ~AVSEEK_FORCE;
    return lseek64(io->fd, off, whence);
}

extern "C" JNIEXPORT jstring JNICALL
Java_it_musicmatch_mobile_NativeLib_decode(JNIEnv* env, jclass, jint fd, jobject sink, jint maxSeconds) {
    jclass sc = env->GetObjectClass(sink);
    jmethodID mFormat = env->GetMethodID(sc, "format", "(IIJ)Z");
    jmethodID mPcm = env->GetMethodID(sc, "pcm", "([FI)Z");
    if (!mFormat || !mPcm) return env->NewStringUTF("interfaccia Java non valida");

    lseek64(fd, 0, SEEK_SET);
    FdIO io{fd};
    const int IOBUF = 64 * 1024;
    uint8_t* iobuf = (uint8_t*) av_malloc(IOBUF);
    AVIOContext* avio = avio_alloc_context(iobuf, IOBUF, 0, &io, io_read, nullptr, io_seek);
    AVFormatContext* fmt = avformat_alloc_context();
    fmt->pb = avio;
    fmt->flags |= AVFMT_FLAG_CUSTOM_IO;
    std::string err;
    AVCodecContext* cc = nullptr;
    SwrContext* swr = nullptr;
    AVPacket* pkt = nullptr;
    AVFrame* fr = nullptr;
    AVChannelLayout inL;
    memset(&inL, 0, sizeof(inL));
    jfloatArray arr = nullptr;
    int arrLen = 0, channels = 0, rate = 0, si = -1;
    long long framesOut = 0, limit = 0;
    bool cancelled = false;
    std::vector<float> out;

    if (avformat_open_input(&fmt, nullptr, nullptr, nullptr) < 0) { fmt = nullptr; err = "formato non riconosciuto"; goto done; }
    // file audio: bastano pochi dati per riconoscere il flusso (l'analisi completa rallenta l'apertura)
    fmt->max_analyze_duration = 2 * AV_TIME_BASE;
    if (avformat_find_stream_info(fmt, nullptr) < 0) { err = "informazioni del flusso non leggibili"; goto done; }
    si = av_find_best_stream(fmt, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (si < 0) { err = "nessuna traccia audio"; goto done; }
    // copertine, video e altre tracce non vengono nemmeno lette
    for (unsigned i = 0; i < fmt->nb_streams; i++) if ((int) i != si) fmt->streams[i]->discard = AVDISCARD_ALL;
    {
        AVStream* st = fmt->streams[si];
        const AVCodec* dec = avcodec_find_decoder(st->codecpar->codec_id);
        if (!dec) { err = std::string("codec non supportato: ") + avcodec_get_name(st->codecpar->codec_id); goto done; }
        cc = avcodec_alloc_context3(dec);
        if (!cc || avcodec_parameters_to_context(cc, st->codecpar) < 0 || avcodec_open2(cc, dec, nullptr) < 0) { err = "decoder non apribile"; goto done; }
    }
    channels = cc->ch_layout.nb_channels;
    rate = cc->sample_rate;
    if (channels <= 0 || rate <= 0) { err = "parametri audio non validi"; goto done; }
    if (cc->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC) av_channel_layout_default(&inL, channels);
    else av_channel_layout_copy(&inL, &cc->ch_layout);
    if (swr_alloc_set_opts2(&swr, &inL, AV_SAMPLE_FMT_FLT, rate, &inL, cc->sample_fmt, rate, 0, nullptr) < 0 || swr_init(swr) < 0) {
        err = "conversione audio non disponibile"; goto done;
    }
    {
        jlong durMs = fmt->duration > 0 ? (jlong) (fmt->duration / 1000) : 0;
        if (!env->CallBooleanMethod(sink, mFormat, rate, channels, durMs) || env->ExceptionCheck()) { cancelled = true; goto done; }
    }
    limit = maxSeconds > 0 ? (long long) maxSeconds * rate : 0;
    pkt = av_packet_alloc();
    fr = av_frame_alloc();
    {
        // il PCM va a Java a blocchi di ~8k frame: molte meno chiamate JNI che un frame del codec alla volta
        const int BATCH = 8192;
        const bool packedFloat = cc->sample_fmt == AV_SAMPLE_FMT_FLT;
        std::vector<float> batch;
        batch.reserve((size_t) (BATCH + 4096) * channels);
        arr = env->NewFloatArray((BATCH + 4096) * channels);
        arrLen = arr ? (BATCH + 4096) * channels : 0;
        if (!arr) { err = "memoria insufficiente"; goto done; }
        auto flush = [&]() -> bool {
            int n = (int) batch.size();
            if (n == 0) return true;
            if (n > arrLen) {
                env->DeleteLocalRef(arr);
                arr = env->NewFloatArray(n);
                arrLen = n;
                if (!arr) return false;
            }
            int frames = n / channels;
            env->SetFloatArrayRegion(arr, 0, n, batch.data());
            batch.clear();
            jboolean ok = env->CallBooleanMethod(sink, mPcm, arr, frames);
            if (env->ExceptionCheck()) return false;
            framesOut += frames;
            if (limit > 0 && framesOut >= limit) return false;
            return ok;
        };
        auto emit = [&](AVFrame* f) -> bool {
            if (f && packedFloat && f->ch_layout.nb_channels == channels && swr_get_delay(swr, rate) == 0) {
                // già float interlacciato: copia diretta, senza conversione
                const float* src = (const float*) f->data[0];
                batch.insert(batch.end(), src, src + (size_t) f->nb_samples * channels);
            } else {
                int inSamples = f ? f->nb_samples : 0;
                int maxOut = swr_get_out_samples(swr, inSamples);
                if (maxOut > 0) {
                    out.resize((size_t) maxOut * channels);
                    uint8_t* o = (uint8_t*) out.data();
                    int got = swr_convert(swr, &o, maxOut, f ? (const uint8_t* const*) f->extended_data : nullptr, inSamples);
                    if (got > 0) batch.insert(batch.end(), out.begin(), out.begin() + (size_t) got * channels);
                }
            }
            if (!f || (int) (batch.size() / channels) >= BATCH) return flush();
            return true;
        };
        bool go = true;
        while (go && av_read_frame(fmt, pkt) >= 0) {
            if (pkt->stream_index == si && avcodec_send_packet(cc, pkt) >= 0) {
                while (avcodec_receive_frame(cc, fr) >= 0) {
                    go = emit(fr);
                    av_frame_unref(fr);
                    if (!go) break;
                }
            }
            av_packet_unref(pkt);
        }
        if (go) {
            avcodec_send_packet(cc, nullptr);
            while (go && avcodec_receive_frame(cc, fr) >= 0) { go = emit(fr); av_frame_unref(fr); }
            if (go) emit(nullptr);
        } else if (!(limit > 0 && framesOut >= limit)) {
            cancelled = true;
        }
    }
    if (framesOut == 0 && !cancelled) err = "nessun campione decodificato";

done:
    if (env->ExceptionCheck()) env->ExceptionClear();
    if (arr) env->DeleteLocalRef(arr);
    if (fr) av_frame_free(&fr);
    if (pkt) av_packet_free(&pkt);
    if (swr) swr_free(&swr);
    av_channel_layout_uninit(&inL);
    if (cc) avcodec_free_context(&cc);
    if (fmt) avformat_close_input(&fmt); // se l'apertura fallisce FFmpeg ha già liberato il contesto
    if (avio) { av_freep(&avio->buffer); avio_context_free(&avio); }
    if (cancelled) return env->NewStringUTF("annullato");
    return err.empty() ? nullptr : env->NewStringUTF(err.c_str());
}

// ================================================================= LAME: MP3
struct Mp3 { lame_global_flags* g; std::vector<unsigned char> buf; };

extern "C" JNIEXPORT jlong JNICALL
Java_it_musicmatch_mobile_NativeLib_mp3Open(JNIEnv*, jclass, jint rate, jint ch, jint kbps) {
    lame_global_flags* g = lame_init();
    if (!g) return 0;
    lame_set_in_samplerate(g, rate);
    lame_set_num_channels(g, ch);
    int outRate = rate;
    if (rate > 48000) outRate = (rate % 44100 == 0) ? 44100 : 48000;
    lame_set_out_samplerate(g, outRate);
    lame_set_mode(g, ch == 1 ? MONO : JOINT_STEREO);
    lame_set_VBR(g, vbr_off);
    lame_set_brate(g, kbps);
    lame_set_quality(g, 2);
    lame_set_write_id3tag_automatic(g, 0);
    lame_set_bWriteVbrTag(g, 1);
    if (lame_init_params(g) < 0) { lame_close(g); return 0; }
    Mp3* m = new Mp3();
    m->g = g;
    return (jlong) m;
}

static jbyteArray toBytes(JNIEnv* env, const unsigned char* d, int n) {
    if (n < 0) n = 0;
    jbyteArray a = env->NewByteArray(n);
    if (a && n > 0) env->SetByteArrayRegion(a, 0, n, (const jbyte*) d);
    return a;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_it_musicmatch_mobile_NativeLib_mp3Encode(JNIEnv* env, jclass, jlong h, jfloatArray pcm, jint frames) {
    Mp3* m = (Mp3*) h;
    int ch = lame_get_num_channels(m->g);
    size_t cap = (size_t) (1.25 * frames + 7200);
    if (m->buf.size() < cap) m->buf.resize(cap);
    jfloat* p = env->GetFloatArrayElements(pcm, nullptr);
    int n;
    if (ch == 1) n = lame_encode_buffer_ieee_float(m->g, p, p, frames, m->buf.data(), (int) cap);
    else n = lame_encode_buffer_interleaved_ieee_float(m->g, p, frames, m->buf.data(), (int) cap);
    env->ReleaseFloatArrayElements(pcm, p, JNI_ABORT);
    return toBytes(env, m->buf.data(), n);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_it_musicmatch_mobile_NativeLib_mp3Flush(JNIEnv* env, jclass, jlong h) {
    Mp3* m = (Mp3*) h;
    if (m->buf.size() < 7200) m->buf.resize(7200);
    int n = lame_encode_flush(m->g, m->buf.data(), (int) m->buf.size());
    return toBytes(env, m->buf.data(), n);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_it_musicmatch_mobile_NativeLib_mp3Tag(JNIEnv* env, jclass, jlong h) {
    Mp3* m = (Mp3*) h;
    unsigned char b[8192];
    size_t n = lame_get_lametag_frame(m->g, b, sizeof(b));
    return toBytes(env, b, n > sizeof(b) ? 0 : (int) n);
}

extern "C" JNIEXPORT void JNICALL
Java_it_musicmatch_mobile_NativeLib_mp3Close(JNIEnv*, jclass, jlong h) {
    Mp3* m = (Mp3*) h;
    if (!m) return;
    lame_close(m->g);
    delete m;
}

// ================================================================= libFLAC
extern "C" JNIEXPORT jlong JNICALL
Java_it_musicmatch_mobile_NativeLib_flacOpen(JNIEnv* env, jclass, jstring path, jint rate, jint ch, jint bits) {
    FLAC__StreamEncoder* e = FLAC__stream_encoder_new();
    if (!e) return 0;
    FLAC__stream_encoder_set_channels(e, (unsigned) ch);
    FLAC__stream_encoder_set_bits_per_sample(e, (unsigned) bits);
    FLAC__stream_encoder_set_sample_rate(e, (unsigned) rate);
    FLAC__stream_encoder_set_compression_level(e, 5);
    FLAC__stream_encoder_set_verify(e, false);
    std::string p = jstr(env, path);
    if (FLAC__stream_encoder_init_file(e, p.c_str(), nullptr, nullptr) != FLAC__STREAM_ENCODER_INIT_STATUS_OK) {
        FLAC__stream_encoder_delete(e);
        return 0;
    }
    return (jlong) e;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_it_musicmatch_mobile_NativeLib_flacWrite(JNIEnv* env, jclass, jlong h, jintArray samples, jint frames) {
    FLAC__StreamEncoder* e = (FLAC__StreamEncoder*) h;
    jint* p = env->GetIntArrayElements(samples, nullptr);
    FLAC__bool ok = FLAC__stream_encoder_process_interleaved(e, (const FLAC__int32*) p, (unsigned) frames);
    env->ReleaseIntArrayElements(samples, p, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_it_musicmatch_mobile_NativeLib_flacClose(JNIEnv*, jclass, jlong h) {
    FLAC__StreamEncoder* e = (FLAC__StreamEncoder*) h;
    if (!e) return JNI_FALSE;
    FLAC__bool ok = FLAC__stream_encoder_finish(e);
    FLAC__stream_encoder_delete(e);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// ================================================================= Chromaprint
extern "C" JNIEXPORT jlong JNICALL
Java_it_musicmatch_mobile_NativeLib_fpStart(JNIEnv*, jclass, jint rate, jint ch) {
    ChromaprintContext* c = chromaprint_new(CHROMAPRINT_ALGORITHM_DEFAULT);
    if (!c) return 0;
    if (!chromaprint_start(c, rate, ch)) { chromaprint_free(c); return 0; }
    return (jlong) c;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_it_musicmatch_mobile_NativeLib_fpFeed(JNIEnv* env, jclass, jlong h, jshortArray data, jint samples) {
    ChromaprintContext* c = (ChromaprintContext*) h;
    jshort* p = env->GetShortArrayElements(data, nullptr);
    int ok = chromaprint_feed(c, (const int16_t*) p, samples);
    env->ReleaseShortArrayElements(data, p, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_it_musicmatch_mobile_NativeLib_fpFinish(JNIEnv* env, jclass, jlong h) {
    ChromaprintContext* c = (ChromaprintContext*) h;
    if (!c) return nullptr;
    jstring res = nullptr;
    char* fp = nullptr;
    if (chromaprint_finish(c) && chromaprint_get_fingerprint(c, &fp) && fp) {
        res = env->NewStringUTF(fp);
        chromaprint_dealloc(fp);
    }
    chromaprint_free(c);
    return res;
}

// ================================================================= TagLib su descrittore
class FdStream : public TagLib::IOStream {
public:
    FdStream(int fd, const std::string& name, bool ro) : fd_(fd), name_(name), ro_(ro) {}

    TagLib::FileName name() const override { return name_.c_str(); }

    TagLib::ByteVector readBlock(size_t length) override {
        if (length == 0) return TagLib::ByteVector();
        TagLib::ByteVector v((unsigned int) length, 0);
        ssize_t n;
        do { n = ::read(fd_, v.data(), length); } while (n < 0 && errno == EINTR);
        if (n < 0) n = 0;
        v.resize((unsigned int) n);
        return v;
    }

    void writeBlock(const TagLib::ByteVector& data) override {
        if (ro_ || data.isEmpty()) return;
        off64_t pos = lseek64(fd_, 0, SEEK_CUR);
        if (pwriteAll(fd_, data.data(), data.size(), pos)) lseek64(fd_, pos + data.size(), SEEK_SET);
    }

    void insert(const TagLib::ByteVector& data, TagLib::offset_t start = 0, size_t replace = 0) override {
        if (ro_) return;
        if (data.size() == replace) {
            pwriteAll(fd_, data.data(), data.size(), start);
            lseek64(fd_, start + data.size(), SEEK_SET);
            return;
        }
        TagLib::offset_t len = length();
        TagLib::offset_t tailStart = start + (TagLib::offset_t) replace;
        if (tailStart > len) tailStart = len;
        size_t tailLen = (size_t) (len - tailStart);
        std::vector<char> tail(tailLen);
        if (tailLen > 0 && !preadAll(fd_, tail.data(), tailLen, tailStart)) return;
        pwriteAll(fd_, data.data(), data.size(), start);
        if (tailLen > 0) pwriteAll(fd_, tail.data(), tailLen, start + data.size());
        TagLib::offset_t newLen = start + data.size() + (TagLib::offset_t) tailLen;
        if (newLen < len) ftruncate64(fd_, newLen);
        lseek64(fd_, start + data.size(), SEEK_SET);
    }

    void removeBlock(TagLib::offset_t start = 0, size_t length = 0) override {
        if (ro_ || length == 0) return;
        TagLib::offset_t len = this->length();
        TagLib::offset_t tailStart = start + (TagLib::offset_t) length;
        if (tailStart > len) tailStart = len;
        size_t tailLen = (size_t) (len - tailStart);
        std::vector<char> tail(tailLen);
        if (tailLen > 0 && !preadAll(fd_, tail.data(), tailLen, tailStart)) return;
        if (tailLen > 0) pwriteAll(fd_, tail.data(), tailLen, start);
        ftruncate64(fd_, start + (TagLib::offset_t) tailLen);
        lseek64(fd_, start, SEEK_SET);
    }

    bool readOnly() const override { return ro_; }
    bool isOpen() const override { return fd_ >= 0; }

    void seek(TagLib::offset_t offset, Position p = Beginning) override {
        lseek64(fd_, offset, p == Beginning ? SEEK_SET : p == Current ? SEEK_CUR : SEEK_END);
    }

    void clear() override {}
    TagLib::offset_t tell() const override { return lseek64(fd_, 0, SEEK_CUR); }

    TagLib::offset_t length() override {
        struct stat st;
        return fstat(fd_, &st) == 0 ? (TagLib::offset_t) st.st_size : 0;
    }

    void truncate(TagLib::offset_t length) override { if (!ro_) ftruncate64(fd_, length); }

private:
    int fd_;
    std::string name_;
    bool ro_;
};

static TagLib::String tstr(const std::string& s) { return TagLib::String(s, TagLib::String::UTF8); }

// campi: 0 titolo, 1 artista, 2 album, 3 artista album, 4 anno, 5 traccia, 6 tracce totali, 7 commento
extern "C" JNIEXPORT jobjectArray JNICALL
Java_it_musicmatch_mobile_NativeLib_tagRead(JNIEnv* env, jclass, jint fd, jstring name) {
    lseek64(fd, 0, SEEK_SET);
    FdStream stream(fd, jstr(env, name), true);
    TagLib::FileRef f(&stream, false);
    jclass sc = env->FindClass("java/lang/String");
    jobjectArray out = env->NewObjectArray(8, sc, nullptr);
    if (f.isNull()) return out;
    TagLib::PropertyMap pm = f.properties();
    const char* keys[] = {"TITLE", "ARTIST", "ALBUM", "ALBUMARTIST", "DATE", "TRACKNUMBER", "", "COMMENT"};
    for (int i = 0; i < 8; i++) {
        if (!keys[i][0] || !pm.contains(keys[i]) || pm[keys[i]].isEmpty()) continue;
        std::string v = pm[keys[i]].front().to8Bit(true);
        env->SetObjectArrayElement(out, i, env->NewStringUTF(v.c_str()));
    }
    return out;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_it_musicmatch_mobile_NativeLib_tagWrite(JNIEnv* env, jclass, jint fd, jstring name, jobjectArray fields,
                                              jbyteArray cover, jstring coverMime) {
    lseek64(fd, 0, SEEK_SET);
    FdStream stream(fd, jstr(env, name), false);
    TagLib::FileRef f(&stream, false);
    if (f.isNull()) return JNI_FALSE;
    std::string v[8];
    jsize n = env->GetArrayLength(fields);
    for (int i = 0; i < 8 && i < n; i++) {
        jstring s = (jstring) env->GetObjectArrayElement(fields, i);
        v[i] = jstr(env, s);
        if (s) env->DeleteLocalRef(s);
    }
    TagLib::PropertyMap pm = f.properties();
    const char* keys[] = {"TITLE", "ARTIST", "ALBUM", "ALBUMARTIST", "DATE", "", "", "COMMENT"};
    for (int i = 0; i < 8; i++) if (keys[i][0] && !v[i].empty()) pm.replace(keys[i], TagLib::StringList(tstr(v[i])));
    if (!v[5].empty()) pm.replace("TRACKNUMBER", TagLib::StringList(tstr(v[6].empty() ? v[5] : v[5] + "/" + v[6])));
    f.setProperties(pm);
    if (cover && env->GetArrayLength(cover) > 0) {
        jsize len = env->GetArrayLength(cover);
        jbyte* b = env->GetByteArrayElements(cover, nullptr);
        TagLib::VariantMap pic;
        pic["data"] = TagLib::ByteVector((const char*) b, (unsigned int) len);
        pic["mimeType"] = tstr(jstr(env, coverMime).empty() ? "image/jpeg" : jstr(env, coverMime));
        pic["description"] = TagLib::String("");
        pic["pictureType"] = TagLib::String("Front Cover");
        env->ReleaseByteArrayElements(cover, b, JNI_ABORT);
        TagLib::List<TagLib::VariantMap> pics;
        pics.append(pic);
        f.setComplexProperties("PICTURE", pics);
    }
    return f.save() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_it_musicmatch_mobile_NativeLib_versions(JNIEnv* env, jclass) {
    std::string s = std::string("FFmpeg ") + av_version_info() + " • LAME " + get_lame_version() + " • FLAC " + FLAC__VERSION_STRING
                    + " • TagLib " + std::to_string(TAGLIB_MAJOR_VERSION) + "." + std::to_string(TAGLIB_MINOR_VERSION) + "." + std::to_string(TAGLIB_PATCH_VERSION)
                    + " • Chromaprint " + chromaprint_get_version();
    return env->NewStringUTF(s.c_str());
}
