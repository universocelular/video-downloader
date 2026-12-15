from urllib.parse import parse_qs, urlparse

from yt_dlp.postprocessor.common import PostProcessor

# Clients whose YouTube direct links stop with HTTP 403 after about a minute of the video,
# named as the `c` parameter those links carry. The HLS copies of the same client download whole.
_CUTOFF_CLIENTS = {'VISIONOS'}


class RemoveCutoffYoutubeFormatsPP(PostProcessor):
    """Removes the YouTube direct links that stop after about a minute, when other formats can take their place.

    Runs at pre_process, before format selection, so yt-dlp never picks a link that would fail halfway.
    It judges the links themselves, so clips and other pages that hand over YouTube formats are covered too.
    The links stay when no other format could provide the video or the audio.
    """

    def run(self, info):
        formats = info.get('formats')
        if not formats:
            return [], info

        kept = [f for f in formats if not self._is_cutoff_link(f)]
        removed = len(formats) - len(kept)
        if removed and self._may_carry(kept, 'vcodec') and self._may_carry(kept, 'acodec'):
            info['formats'] = kept
            self.to_screen(f'Skipping {removed} formats that YouTube stops serving after about a minute')
        return [], info

    @staticmethod
    def _is_cutoff_link(fmt):
        url = fmt.get('url')
        if not isinstance(url, str) or str(fmt.get('protocol')).startswith('m3u8'):
            return False
        link = urlparse(url)
        return ((link.hostname or '').endswith('.googlevideo.com')
                and any(client in _CUTOFF_CLIENTS for client in parse_qs(link.query).get('c', [])))

    @staticmethod
    def _may_carry(formats, codec_field):
        """Whether some format may hold this kind of stream: `none` means it has none, a missing codec is unknown"""
        return any(f.get(codec_field) != 'none' and f.get('protocol') != 'mhtml' for f in formats)
