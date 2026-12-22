# Two Facebook fixes for yt-dlp 2026.11.23; Video Downloader passes this folder's parent with --plugin-dirs.
#
# 1. Group posts (facebook.com/groups/…/permalink/…, often reached from a share/v/ link): since late 2026
#    Facebook names the post's data "node_v2" instead of "node", and yt-dlp skips it, so it ends with
#    "No video formats found!". The page is fixed by renaming the key before yt-dlp's own extractor reads it.
#    Drop this once yt-dlp reads "node_v2" itself.
# 2. Photo posts with background music (often reached from a share/p/ link): Facebook plays them like a
#    video, but there is no video file, only the photo(s) and a stretch of a song, so yt-dlp ends with
#    "No video found". Here the song stretch becomes the download, and PhotoMusicVideoPP joins it with the
#    photo(s) into an MP4. With --extract-audio the whole song is kept instead.
import os

from yt_dlp.extractor.facebook import FacebookIE
from yt_dlp.postprocessor.ffmpeg import FFmpegPostProcessor, FFmpegPostProcessorError
from yt_dlp.utils import ExtractorError, int_or_none, prepend_extension, unescapeHTML

_PHOTOS_KEY = '_vd_music_photos'


class FacebookNodeV2IE(FacebookIE, plugin_name='nodev2'):
    def _download_webpage(self, *args, **kwargs):
        webpage = super()._download_webpage(*args, **kwargs)
        url = str(args[0] if args else '')
        if isinstance(webpage, str) and '/video/tahoe/' not in url:
            if '"node_v2":' in webpage and '/groups/' in url:
                webpage = webpage.replace('"node_v2":', '"node":')
            self._vd_post_page = webpage
        return webpage

    def _extract_from_url(self, url, video_id):
        self._vd_post_page = None
        try:
            return super()._extract_from_url(url, video_id)
        except ExtractorError:
            # Without a sign-in yt-dlp may stop with "only available for registered users" although the
            # page carries the post; with one it stops with "No video found". Either way the page decides.
            info = self._vd_photo_with_music(self._vd_post_page, video_id)
            if not info:
                raise
            if not any(isinstance(pp, PhotoMusicVideoPP) for pp in self._downloader._pps['post_process']):
                self._downloader.add_post_processor(PhotoMusicVideoPP(self._downloader), when='post_process')
            return info

    def _vd_photo_with_music(self, webpage, video_id):
        if not webpage or '"post_level_music_info":' not in webpage:
            return None
        # Only the post itself: the page also carries the profile's other posts, related posts and comments,
        # each with their own photos and songs. The post is the request's data.node_v2 (data.node in groups).
        story = next((node for data in self._parse_all_data_sjs(webpage) for node in self._vd_find_posts(data)), None)
        if not story:
            return None
        photos = {}
        for attachment in story.get('attachments') or []:
            styled = ((attachment or {}).get('styles') or {}).get('attachment') or {}
            for item in [styled.get('media')] + [(node or {}).get('media') for node in
                                                 ((styled.get('all_subattachments') or {}).get('nodes') or [])]:
                if isinstance(item, dict) and item.get('__typename') == 'Photo' and item.get('id'):
                    photos.setdefault(str(item['id']), self._vd_largest_image(item))
        music = self._vd_find_music(story.get('comet_sections'))
        audio_url = next((e.get('url') for e in ((music or {}).get('audio_asset') or {}).get('audio_encodings') or []
                          if isinstance(e, dict) and e.get('url')), None)
        images = [image for image in photos.values() if image]
        if not audio_url or not images:
            return None
        start = (int_or_none(music.get('start_time_in_ms')) or 0) / 1000
        duration = (int_or_none(music.get('duration_in_ms')) or 0) / 1000 or None
        uploader = self._og_search_title(webpage, default=None)
        title = self._og_search_description(webpage, default=None) or uploader or video_id
        return {
            'id': video_id,
            'title': title,
            'uploader': uploader,
            'thumbnail': images[0]['url'],
            'duration': duration,
            'formats': [{
                'format_id': 'photo-music',
                'url': audio_url,
                'ext': 'm4a',
                'vcodec': 'none',
                'acodec': 'aac',
                'format_note': f'{len(images)} foto(s) con música',
            }],
            _PHOTOS_KEY: {'images': images, 'start': start, 'duration': duration},
        }

    @classmethod
    def _vd_find_posts(cls, obj):
        if isinstance(obj, dict):
            data = (obj.get('result') or {}).get('data') if isinstance(obj.get('result'), dict) else None
            if isinstance(data, dict):
                for key in ('node_v2', 'node'):
                    if isinstance(data.get(key), dict) and isinstance(data[key].get('attachments'), list):
                        yield data[key]
            for value in obj.values():
                yield from cls._vd_find_posts(value)
        elif isinstance(obj, list):
            for value in obj:
                yield from cls._vd_find_posts(value)

    @classmethod
    def _vd_find_music(cls, obj):
        if isinstance(obj, dict):
            if isinstance(obj.get('post_level_music_info'), dict):
                return obj['post_level_music_info']
            values = [v for k, v in obj.items() if k != 'feedback']
        elif isinstance(obj, list):
            values = obj
        else:
            return None
        return next(filter(None, map(cls._vd_find_music, values)), None)

    @staticmethod
    def _vd_largest_image(photo):
        candidates = [v for v in photo.values() if isinstance(v, dict) and isinstance(v.get('uri'), str)]
        best = max(candidates, key=lambda v: (int_or_none(v.get('width')) or 0) * (int_or_none(v.get('height')) or 0),
                   default=None)
        return best and {'url': unescapeHTML(best['uri']),
                         'width': int_or_none(best.get('width')), 'height': int_or_none(best.get('height'))}


class PhotoMusicVideoPP(FFmpegPostProcessor):
    """Join a downloaded song stretch with the post's photo(s) into an MP4 (H.264/AAC) video."""

    def run(self, info):
        spec = info.get(_PHOTOS_KEY)
        params_pps = self._downloader.params.get('postprocessors') or []
        if not spec or any(pp.get('key') == 'FFmpegExtractAudio' for pp in params_pps):
            return [], info
        audio = info['filepath']
        base = os.path.splitext(audio)[0]
        images = []
        try:
            for number, image in enumerate(spec['images']):
                path = f'{base}.photo{number}.jpg'
                with self._downloader.urlopen(image['url']) as response, open(path, 'wb') as file:
                    file.write(response.read())
                images.append(path)
            target = base + '.mp4'
            temp = prepend_extension(target, 'temp')
            self._make_video(images, audio, spec, temp)
            os.replace(temp, target)
        finally:
            for path in images:
                if os.path.exists(path):
                    os.remove(path)
        info.update({'filepath': target, 'ext': 'mp4'})
        return ([audio] if audio != target else []), info

    def _make_video(self, images, audio, spec, out):
        duration = spec.get('duration') or self._get_real_duration(audio) or 30
        each = duration / len(images)
        # Every photo is fitted into the first photo's shape, 1080 pixels wide (even sizes, as H.264 needs).
        first = spec['images'][0]
        if not (first.get('width') and first.get('height')):
            first = self.get_metadata_object(images[0])['streams'][0]
        width = 1080
        height = 2 * round(width * (first.get('height') or 1350) / (first.get('width') or width) / 2)
        height = min(max(height, 2 * round(width * 9 / 16 / 2)), 1920)
        inputs, chains = [], []
        for number, path in enumerate(images):
            inputs.append((path, ['-loop', '1', '-framerate', '30', '-t', f'{each:.3f}']))
            chains.append(f'[{number}:v]scale={width}:{height}:force_original_aspect_ratio=decrease,'
                          f'pad={width}:{height}:(ow-iw)/2:(oh-ih)/2,setsar=1,format=yuv420p[v{number}]')
        inputs.append((audio, ['-ss', f"{spec.get('start') or 0:.3f}", '-t', f'{duration:.3f}']))
        joined = ''.join(f'[v{n}]' for n in range(len(images)))
        graph = ';'.join(chains) + f';{joined}concat=n={len(images)}:v=1:a=0[v]'
        common = ['-filter_complex', graph, '-map', '[v]', '-map', f'{len(images)}:a', '-map_metadata', str(len(images)),
                  '-c:a', 'aac', '-shortest', '-movflags', '+faststart']
        try:
            self.real_run_ffmpeg(inputs, [(out, common + ['-c:v', 'libx264', '-preset', 'veryfast', '-tune', 'stillimage'])])
        except FFmpegPostProcessorError:
            self.report_warning('libx264 is unavailable; using the mpeg4 encoder')
            self.real_run_ffmpeg(inputs, [(out, common + ['-c:v', 'mpeg4', '-q:v', '3'])])
