import time

from yt_dlp.extractor.youtube import YoutubeIE
from yt_dlp.utils import ExtractorError

# The YouTube cookies yt-dlp sets itself: the language (PREF) and the consent (SOCS). A signed-out visitor's other
# YouTube cookies (VISITOR_INFO1_LIVE, YSC, __Secure-YNID, ...) make up the identity YouTube judged, so a new visitor
# starts without them.
_KEPT_COOKIES = frozenset({'PREF', 'SOCS'})
# The cookies yt-dlp reads to tell whether an account is signed in. With any of them the cookies belong to an
# account, even one yt-dlp no longer counts as signed in, and the plugin leaves them alone.
_ACCOUNT_COOKIES = frozenset({'LOGIN_INFO', 'SAPISID', '__Secure-1PAPISID', '__Secure-3PAPISID'})
# 3 of 8 new visitors got through in tests (December 2026). After a rejected visitor that leaves 7 new ones,
# so at that rate about 4% of links still fail
_ATTEMPTS = 8


class _BotCheck(ExtractorError):
    pass


class NewVisitorYoutubeIE(YoutubeIE, plugin_name='newvisitor'):
    """Answers YouTube's "Sign in to confirm you're not a bot" by trying again as a new signed-out visitor.

    YouTube asks that of some signed-out visitors and keeps asking every time they come back, while other visitors on
    the same connection are let through. The visitor is recognized by cookies, which yt-dlp saves to the cookies file,
    so retrying with the same file kept failing. Each new try drops those cookies first, and a visitor turned away on
    the last try is dropped too, so the cookies file never keeps a visitor YouTube turned away this way.
    When every try of a link fails, YouTube is probably turning away the connection itself, so later links of the same
    run get one try each.
    Account cookies, and a visitor or PO token chosen with --extractor-args, turn the plugin off.
    The check reads YouTube's English wording, which yt-dlp asks for unless a `lang` extractor-arg is set.
    If yt-dlp changes in a way the plugin does not expect, the plugin turns itself off instead of failing the link.
    """
    _newvisitor_state = None  # None outside the retry loop, 'retry' while a new visitor may follow, 'last' on the last try
    _newvisitor_exhausted = False

    def _real_extract(self, url):
        try:
            attempts = (1 if self._newvisitor_exhausted else _ATTEMPTS) if self._newvisitor_may_retry() else 0
            prefix = f'{video_id}: ' if (video_id := self.get_temp_id(url)) else ''
        except Exception as e:
            self.write_debug(f'New-visitor retries are off: {e!r}')
            attempts = 0
        if not attempts:
            return super()._real_extract(url)
        for attempt in range(1, attempts + 1):
            # On the last try the check is reported as yt-dlp reports it without this plugin
            self._newvisitor_state = 'retry' if attempt < attempts else 'last'
            try:
                return super()._real_extract(url)
            except _BotCheck:
                self._drop_visitor_cookies()
                # Worded without "sign in", "login" or "cookies", which the app reads as a sign-in failure
                self.to_screen(f'{prefix}YouTube flagged this visitor as a possible bot; '
                               f'trying again as a new visitor ({attempt + 1}/{attempts})')
                time.sleep(1)
            finally:
                self._newvisitor_state = None

    def raise_no_formats(self, msg, *args, **kwargs):
        # Raised even when --ignore-no-formats-error or --wait-for-video would turn this into a warning:
        # the formats come back with a new visitor, and the last try still reports the usual way
        if self._newvisitor_state is not None and 'not a bot' in str(msg).lower():
            if self._newvisitor_state == 'retry':
                raise _BotCheck(str(msg), expected=True)
            self._newvisitor_exhausted = True
            self._drop_visitor_cookies()
        return super().raise_no_formats(msg, *args, **kwargs)

    def _newvisitor_may_retry(self):
        chosen = (self._configuration_arg('visitor_data', ie_key='youtube', casesense=True)
                  or self._configuration_arg('po_token', ie_key='youtube', casesense=True))
        return not chosen and not self.is_authenticated and not any(
            cookie.name in _ACCOUNT_COOKIES for cookie in self._newvisitor_youtube_cookies())

    def _newvisitor_youtube_cookies(self):
        return [cookie for cookie in self._downloader.cookiejar
                if cookie.domain == 'youtube.com' or cookie.domain.endswith('.youtube.com')]

    def _drop_visitor_cookies(self):
        try:
            jar = self._downloader.cookiejar
            for cookie in self._newvisitor_youtube_cookies():
                if cookie.name not in _KEPT_COOKIES:
                    try:
                        jar.clear(cookie.domain, cookie.path, cookie.name)
                    except KeyError:
                        pass
        except Exception as e:
            self.write_debug(f'Could not drop the YouTube visitor cookies: {e!r}')
