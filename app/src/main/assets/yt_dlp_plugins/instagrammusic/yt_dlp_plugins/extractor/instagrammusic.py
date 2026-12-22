# Instagram photo posts with music; Video Downloader passes this folder's parent with --plugin-dirs.
#
# Instagram shows the photo(s) and plays a stretch of a song over them, but there is no video file, so yt-dlp ends
# with "There is no video in this post". Here the song becomes the download, and PhotoMusicVideoPP (written for the
# same kind of Facebook post) joins it with the photo(s) into an MP4. With --extract-audio the whole song is kept.
# Instagram only names the song to a signed-in account. Without one the app records it while Instagram plays the post
# (postmusic/PostMusicService.kt) and passes the WAV with --extractor-args "instagram:recorded_song=PATH" and
# --enable-file-urls; with neither the post still ends with yt-dlp's error.
import os
import re
import urllib.request
import wave

from yt_dlp.extractor.instagram import InstagramIE
from yt_dlp.utils import int_or_none, parse_qs, traverse_obj, url_or_none

from yt_dlp_plugins.extractor.facebook_node_v2 import _PHOTOS_KEY, PhotoMusicVideoPP

# The stretch Instagram plays when the post does not say how long it is
_DEFAULT_SECONDS = 30


class InstagramPhotoMusicIE(InstagramIE, plugin_name='photomusic'):
    def _extract_product(self, product_info, *args, **kwargs):
        info = super()._extract_product(product_info, *args, **kwargs)
        items = info['entries'] if info.get('_type') == 'playlist' else [info]
        if any(item.get('formats') for item in items):
            return info  # it has a video: yt-dlp downloads it as usual

        product = product_info[0] if isinstance(product_info, list) else product_info
        images = [image for image in map(self._vd_largest_image, items) if image]
        song = self._vd_recorded_song() or self._vd_song(product)
        if not images or not song:
            self.raise_no_formats('There is no video in this post', expected=True)
            return info

        steps = self._downloader._pps['post_process']
        if not any(isinstance(pp, PhotoMusicVideoPP) for pp in steps):
            self._downloader.add_post_processor(PhotoMusicVideoPP(self._downloader), when='post_process')
            # before the user's own steps: a cover, for example, fits in the video but not in a recorded WAV
            steps.insert(0, steps.pop())
        return {
            **{key: value for key, value in info.items() if key not in ('_type', 'entries', 'thumbnails')},
            'thumbnail': images[0]['url'],
            'duration': song['duration'],
            'formats': [{
                'format_id': 'photo-music',
                'url': song['url'],
                'ext': song.get('ext', 'm4a'),
                'vcodec': 'none',
                'acodec': song.get('acodec', 'aac'),
                'format_note': f'{len(images)} foto(s) con música',
            }],
            _PHOTOS_KEY: {'images': images, 'start': song['start'], 'duration': song['duration']},
        }

    def _vd_recorded_song(self):
        path = self._configuration_arg('recorded_song', [None], casesense=True)[0]
        if not path or not os.path.isfile(path):
            return None
        with wave.open(path) as song:
            seconds = song.getnframes() / song.getframerate()
        return {
            'url': 'file:' + urllib.request.pathname2url(path) if os.name == 'nt' else f'file://{urllib.request.pathname2url(path)}',
            'ext': 'wav', 'acodec': 'pcm_s16le', 'start': 0, 'duration': seconds,
        }

    @staticmethod
    def _vd_largest_image(item):
        def size(image):
            # Signed out the sizes are missing, but the address tells them: "stp=c0.182.1440.1440a_dst-webp_s1080x1080"
            # is a square cut out of the photo, "stp=dst-webp_p720x720" a smaller copy and "stp=dst-webp" the photo itself
            style = (parse_qs(image['url']).get('stp') or [''])[0]
            whole = not re.match(r'c[\d.]+a?_', style)
            if image.get('width') and image.get('height'):
                return whole, image['width'] * image['height']
            limit = re.search(r'_[sp](\d+)x(\d+)', style)
            return whole, int(limit[1]) * int(limit[2]) if limit else float('inf')
        return max(item.get('thumbnails') or [], default=None, key=size)

    @staticmethod
    def _vd_song(product):
        # A song from Instagram's library, or the sound of someone's own recording
        for asset_path, use_path in (
            (('music_info', 'music_asset_info'), ('music_info', 'music_consumption_info')),
            (('original_sound_info',), ('original_sound_info', 'consumption_info')),
        ):
            asset = traverse_obj(product, ('music_metadata', *asset_path, {dict})) or {}
            use = traverse_obj(product, ('music_metadata', *use_path, {dict})) or {}
            url = traverse_obj(asset, (('progressive_download_url', 'fast_start_progressive_download_url'),
                                       {url_or_none}, any))
            if not url:
                continue
            start = (int_or_none(use.get('audio_asset_start_time_in_ms')) or 0) / 1000
            seconds = (int_or_none(use.get('overlap_duration_in_ms')) or 0) / 1000 or _DEFAULT_SECONDS
            whole = (int_or_none(asset.get('duration_in_ms')) or 0) / 1000
            if whole > start:
                seconds = min(seconds, whole - start)
            return {'url': url, 'start': start, 'duration': seconds}
        return None
