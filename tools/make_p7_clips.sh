#!/bin/bash
# Makes two short Dolby Vision Profile 7 test clips (FEL and MEL), single-track, as on UHD
# Blu-ray remuxes: an HDR10 base layer, the enhancement layer in NAL 63 and an RPU (NAL 62)
# per frame. Nothing here is film content: the picture is ffmpeg's test pattern and the RPUs
# are libdovi's own test RPUs (dovi_tool repository, MIT licence), repeated per frame.
#   make_p7_clips.sh <dovi_tool binary> <dovi_tool checkout> <output dir> [frames]
# Writes p7_fel.hevc / p7_mel.hevc (Annex-B) and p7_fel.mkv / p7_mel.mkv (with the dvcC).
set -eu
T=$1; SRC=$2; OUT=$3; N=${4:-48}
A=$SRC/assets/tests
mkdir -p "$OUT"; cd "$OUT"
enc() {  # size, file, x265 extras
  ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=$1:rate=24" -frames:v "$N" -c:v libx265 -preset ultrafast \
    -pix_fmt yuv420p10le -x265-params "log-level=error:keyint=24:min-keyint=24:aud=1:repeat-headers=1$3" -f hevc "$2"
}
enc 1280x720 bl.hevc ":colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:hdr10=1:max-cll=1000,400"
enc 640x360 el.hevc ""
for kind in fel mel; do
  # Several different RPUs in turn, so frames differ.
  : > "rpu_$kind.bin"
  for i in $(seq 1 "$N"); do
    case $kind in
      fel) set -- fel_orig fel_rpu source_rpu_replaced_fel_orig ;;
      mel) set -- mel_orig mel_rpu mel_variable_l8_length13 ;;
    esac
    eval f=\${$(( (i - 1) % 3 + 1 ))}
    cat "$A/$f.bin" >> "rpu_$kind.bin"
  done
  "$T" inject-rpu -i el.hevc --rpu-in "rpu_$kind.bin" -o "el_$kind.hevc" > /dev/null
  "$T" mux --bl bl.hevc --el "el_$kind.hevc" -o "p7_$kind.hevc" > /dev/null
  mkvmerge -q -o "p7_$kind.mkv" --default-duration 0:24p "p7_$kind.hevc"
done
rm -f bl.hevc el.hevc el_*.hevc rpu_*.bin
ls -la "$OUT"
