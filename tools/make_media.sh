#!/bin/bash
# Generates the test video and placeholder artwork used by mock_plex.py.
set -e
cd "$(dirname "$0")"; mkdir -p media
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=1280x720:rate=24 -f lavfi -i sine=frequency=440 -t 30 \
  -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac -movflags +faststart media/file.mp4
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=1920x1080:rate=24 -f lavfi -i sine=frequency=330 -t 30 \
  -c:v libx264 -preset ultrafast -b:v 12M -maxrate 12M -bufsize 24M -pix_fmt yuv420p -c:a aac -movflags +faststart media/big.mp4
# A trailer as re-encoded from YouTube: a 2.39:1 picture with uneven, noisy, not quite
# black bars (thicker on top) and a small logo in the top bar. It opens on 5 s of black,
# as many trailers do, so its framing has to be found further in before it shows.
ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=1280x536:rate=24 -f lavfi -i sine=frequency=550 -t 30 \
  -vf "pad=1280:720:0:118:color=0x0e0e0e,noise=alls=7:allf=t,drawbox=x=1190:y=24:w=44:h=12:color=white@0.6:t=fill,fade=in:st=5:d=0.5" \
  -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac -movflags +faststart media/letterbox.mp4
mkdir -p media/hls
# A plain grey picture (for reading subtitle colours off the screen).
ffmpeg -loglevel error -y -f lavfi -i color=c=0x303030:s=1280x720:rate=24 -f lavfi -i sine=frequency=440 -t 30 \
  -c:v libx264 -preset veryfast -pix_fmt yuv420p -c:a aac -movflags +faststart media/plain.mp4
mkdir -p media/hls-plain
ffmpeg -loglevel error -y -i media/plain.mp4 -c copy -f hls -hls_time 4 -hls_playlist_type vod -hls_segment_filename media/hls-plain/seg%d.ts media/hls-plain/index.m3u8
ffmpeg -loglevel error -y -i media/file.mp4 -c copy -f hls -hls_time 4 -hls_playlist_type vod -hls_segment_filename media/hls/seg%d.ts media/hls/index.m3u8
colors=(0x1d2b53 0x7a2e3a 0x134e5e 0x41295a 0x8a5a16 0x2c5364)
for i in 0 1 2 3 4 5; do
  ffmpeg -loglevel error -y -f lavfi -i "color=c=${colors[$i]}:s=260x390,drawbox=x=30:y=250:w=200:h=40:color=white@0.8:t=fill" -frames:v 1 media/poster$i.jpg
  ffmpeg -loglevel error -y -f lavfi -i "gradients=s=1280x720:c0=${colors[$i]}:c1=0xffb347:x0=0:y0=0:x1=1280:y1=720" -frames:v 1 media/art$i.jpg
done
ls -la media
