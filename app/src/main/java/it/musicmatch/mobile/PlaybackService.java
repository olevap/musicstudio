package it.musicmatch.mobile;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import android.app.PendingIntent;
import android.content.Intent;
public class PlaybackService extends MediaSessionService {
 private MediaSession session; private android.media.audiofx.Equalizer eq; private android.media.audiofx.LoudnessEnhancer gain; private ExoPlayer audio; private int effectId=-1; private int normBoost=0; private final android.os.Handler handler=new android.os.Handler(android.os.Looper.getMainLooper()); private final Runnable refresh=new Runnable(){public void run(){if(audio!=null&&audio.isPlaying())applyEffects();handler.postDelayed(this,1500);}};
 /**
  * Volume per brano. ReplayGain (2.7): guadagno brano o album (impostazione "rgAlbum"), anche positivo,
  * applicato con LoudnessEnhancer e limitato dal picco indicato nel tag per non saturare.
  * Poi attenuazione RMS e normalizzazione LUFS salvate per il singolo file.
  */
 @androidx.media3.common.util.UnstableApi private void normalize(android.content.SharedPreferences p){
  float volume=1f;
  int rgBoost=0;
  if(p.getBoolean("replaygain",false)){
   double trackGain=Double.NaN,albumGain=Double.NaN,trackPeak=Double.NaN,albumPeak=Double.NaN;
   for(androidx.media3.common.Tracks.Group group:audio.getCurrentTracks().getGroups()){
    for(int i=0;i<group.length;i++){
     if(!group.isTrackSelected(i))continue;
     androidx.media3.common.Metadata tags=group.getTrackFormat(i).metadata;
     if(tags==null)continue;
     for(int j=0;j<tags.length();j++){
      androidx.media3.common.Metadata.Entry entry=tags.get(j);
      String key="",value="";
      if(entry instanceof androidx.media3.extractor.metadata.id3.TextInformationFrame){androidx.media3.extractor.metadata.id3.TextInformationFrame t=(androidx.media3.extractor.metadata.id3.TextInformationFrame)entry;key=t.description==null?"":t.description;value=t.values.isEmpty()?"":t.values.get(0);}
      else if(entry instanceof androidx.media3.extractor.metadata.vorbis.VorbisComment){androidx.media3.extractor.metadata.vorbis.VorbisComment t=(androidx.media3.extractor.metadata.vorbis.VorbisComment)entry;key=t.key;value=t.value;}
      double v=parseNumber(value);
      if(Double.isNaN(v))continue;
      if("REPLAYGAIN_TRACK_GAIN".equalsIgnoreCase(key))trackGain=v;
      else if("REPLAYGAIN_ALBUM_GAIN".equalsIgnoreCase(key))albumGain=v;
      else if("REPLAYGAIN_TRACK_PEAK".equalsIgnoreCase(key))trackPeak=v;
      else if("REPLAYGAIN_ALBUM_PEAK".equalsIgnoreCase(key))albumPeak=v;
     }
    }
   }
   boolean album=p.getBoolean("rgAlbum",false)&&!Double.isNaN(albumGain);
   double db=album?albumGain:!Double.isNaN(trackGain)?trackGain:albumGain;
   double peak=album?albumPeak:!Double.isNaN(trackPeak)?trackPeak:albumPeak;
   if(!Double.isNaN(db)){
    if(db<=0)volume=(float)Math.pow(10,Math.max(-30,db)/20);
    else{
     double room=!Double.isNaN(peak)&&peak>0?-20*Math.log10(peak):6; // spazio prima di 0 dBFS
     rgBoost=(int)Math.round(Math.max(0,Math.min(Math.min(db,room),15))*100);
    }
   }
  }
  normBoost=rgBoost;
  if(audio.getCurrentMediaItem()!=null){
   String id=audio.getCurrentMediaItem().mediaId;
   volume=Math.min(volume,p.getFloat("rms:"+id,1f));
   float n=p.getFloat("lufs:"+id,0f);
   if(n<0){volume*=(float)Math.pow(10,Math.max(-40,n)/20);normBoost=0;}
   else if(n>0)normBoost=Math.round(Math.min(20,n)*100); // la normalizzazione del singolo file prevale
  }
  if(Math.abs(audio.getVolume()-volume)>.001f)audio.setVolume(volume);
 }

 /** "-3.20 dB" o "0.987654" → numero; NaN se non leggibile. */
 static double parseNumber(String s){
  try{double v=Double.parseDouble(s.toLowerCase(java.util.Locale.ROOT).replace("db","").replace(',','.').trim());return Double.isFinite(v)?v:Double.NaN;}
  catch(Exception e){return Double.NaN;}
 }
 private void releaseEffects(){if(eq!=null){eq.release();eq=null;}if(gain!=null){gain.release();gain=null;}}
 @androidx.media3.common.util.UnstableApi private void applyEffects(){if(audio==null)return;int id=audio.getAudioSessionId();if(id<=0)return; if(id!=effectId){releaseEffects();effectId=id;try{eq=new android.media.audiofx.Equalizer(0,id);}catch(RuntimeException ignored){}try{gain=new android.media.audiofx.LoudnessEnhancer(id);}catch(RuntimeException ignored){}} android.content.SharedPreferences p=getSharedPreferences("audio",0);normalize(p);try{if(eq!=null){short[] range=eq.getBandLevelRange();for(short b=0;b<eq.getNumberOfBands();b++){int f=eq.getCenterFreq(b)/1000;int level=p.getInt(f<250?"bass":f<2500?"mid":"treble",0)*100;eq.setBandLevel(b,(short)Math.max(range[0],Math.min(range[1],level)));}eq.setEnabled(p.getBoolean("eq",false));}}catch(RuntimeException ignored){}try{if(gain!=null){int g=p.getInt("gain",0)*100+normBoost;gain.setTargetGain(g);gain.setEnabled(g>0);}}catch(RuntimeException ignored){}}
 @Override public void onCreate(){super.onCreate();ExoPlayer player=new ExoPlayer.Builder(this).build();player.setAudioAttributes(new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),true);player.setHandleAudioBecomingNoisy(true);audio=player;player.addListener(new androidx.media3.common.Player.Listener(){public void onIsPlayingChanged(boolean p){applyEffects();}public void onTracksChanged(androidx.media3.common.Tracks t){applyEffects();}});handler.post(refresh);session=new MediaSession.Builder(this,player).setSessionActivity(PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT)).build();}
 @Override public MediaSession onGetSession(MediaSession.ControllerInfo info){return session;}
 @Override public void onDestroy(){handler.removeCallbacks(refresh);releaseEffects();audio=null;if(session!=null){session.getPlayer().release();session.release();session=null;}super.onDestroy();}
}
