package ai.qiaomu.sip;

import org.junit.Test;
import static org.junit.Assert.*;

public final class SipAndroidCoreTest {
    @Test
    public void normalizesWebDavUrlsAndRejectsInsecureHttp() {
        assertEquals(
                "https://dav.jianguoyun.com/dav/SipBooks",
                SipWebDavSync.normalizeRootUrl("https://dav.jianguoyun.com/dav/", "/SipBooks"));
        assertEquals(
                "https://dav.jianguoyun.com/dav/SipBooks",
                SipWebDavSync.normalizeRootUrl("https://dav.jianguoyun.com/dav/SipBooks/", "/SipBooks"));
        assertEquals(
                "https://dav.jianguoyun.com/dav/SipBooks/_sip/sync/vocab.json",
                SipWebDavSync.buildTargetUrl("https://dav.jianguoyun.com/dav/SipBooks", "_sip/sync/vocab.json"));
        try {
            SipWebDavSync.normalizeRootUrl("http://example.com/dav", "/SipBooks");
            fail("Expected HTTP WebDAV URL to be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("HTTPS"));
        }
    }

    @Test
    public void resolvesDesktopThemesAndFourUiLocales() {
        assertEquals(5, SipAppearance.THEMES.length);
        assertEquals("frost-amber", SipAppearance.findTheme(null).id);
        assertEquals("celadon-rain", SipAppearance.findTheme("celadon-rain").id);

        assertEquals("zh-CN", SipAppearance.matchBcp47("zh-Hans-CN"));
        assertEquals("zh-TW", SipAppearance.matchBcp47("zh-Hant-HK"));
        assertEquals("ja", SipAppearance.matchBcp47("ja-JP"));
        assertEquals("en", SipAppearance.matchBcp47("en-US"));

        assertEquals("Read", SipAppearance.navLabel("阅读", "en"));
        assertEquals("書庫", SipAppearance.navLabel("书库", "zh-TW"));
        assertEquals("単語", SipAppearance.navLabel("生词", "ja"));
    }
}
