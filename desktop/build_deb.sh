#!/bin/sh
# Crea il pacchetto .deb di MusicStudio Desktop (Debian, Ubuntu, Linux Mint).
set -eu
cd "$(dirname "$0")"
VER=$(sed -n 's/^VERSION = "\(.*\)"/\1/p' musicstudio/__init__.py)
PKG=musicstudio-desktop
OUT=build/${PKG}_${VER}_all
rm -rf "$OUT"
mkdir -p "$OUT/DEBIAN" "$OUT/usr/lib/musicstudio" "$OUT/usr/bin" "$OUT/usr/share/applications" \
         "$OUT/usr/share/icons/hicolor/scalable/apps" "$OUT/usr/share/doc/$PKG"
cp main.py "$OUT/usr/lib/musicstudio/"
cp -r musicstudio "$OUT/usr/lib/musicstudio/"
find "$OUT" -name __pycache__ -type d -prune -exec rm -rf {} +
cp musicstudio/icone/hicolor/scalable/apps/musicstudio.svg "$OUT/usr/share/icons/hicolor/scalable/apps/"
cat > "$OUT/usr/bin/musicstudio" <<'SH'
#!/bin/sh
exec python3 /usr/lib/musicstudio/main.py "$@"
SH
chmod 755 "$OUT/usr/bin/musicstudio"
cat > "$OUT/usr/share/applications/musicstudio.desktop" <<'DT'
[Desktop Entry]
Type=Application
Name=MusicStudio
GenericName=Organizza e normalizza la musica
Comment=Rinomina, correggi i nomi, organizza le cartelle per artista e album, normalizza il volume (EBU R128)
Exec=musicstudio %f
Icon=musicstudio
Terminal=false
Categories=AudioVideo;Audio;Utility;
Keywords=musica;mp3;flac;tag;loudness;normalizzazione;rinomina;organizza;
StartupWMClass=musicstudio
MimeType=inode/directory;
DT
cat > "$OUT/usr/share/doc/$PKG/copyright" <<'CP'
MusicStudio Desktop - olevap
Liste di parole (correzione nomi): FrequencyWords di Hermit Dave, licenza MIT.
CP
SIZE=$(du -sk "$OUT/usr" | cut -f1)
cat > "$OUT/DEBIAN/control" <<CT
Package: $PKG
Version: $VER
Section: sound
Priority: optional
Architecture: all
Installed-Size: $SIZE
Depends: python3 (>= 3.8), python3-gi, gir1.2-gtk-3.0, python3-mutagen, ffmpeg
Maintainer: olevap <olevap@users.noreply.github.com>
Homepage: https://github.com/olevap/musicstudio
Description: MusicStudio - organizza, rinomina e normalizza la musica
 Versione desktop di MusicStudio per Debian, Ubuntu e Linux Mint.
 - Organizza: cartelle Artista/Album (Anno), rinomina dei file, tag
 - Correzione nomi: parole attaccate, accenti, brani simili, riferimenti superflui
 - Normalizzazione EBU R128 con master M4A, MP3 320 o FLAC 24 bit
CT
cat > "$OUT/DEBIAN/postinst" <<'PI'
#!/bin/sh
set -e
command -v update-desktop-database >/dev/null && update-desktop-database -q /usr/share/applications || true
command -v gtk-update-icon-cache >/dev/null && gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true
exit 0
PI
cp "$OUT/DEBIAN/postinst" "$OUT/DEBIAN/postrm"
chmod 755 "$OUT/DEBIAN/postinst" "$OUT/DEBIAN/postrm"
dpkg-deb --root-owner-group --build "$OUT" "build/${PKG}_${VER}_all.deb"
echo "build/${PKG}_${VER}_all.deb"
