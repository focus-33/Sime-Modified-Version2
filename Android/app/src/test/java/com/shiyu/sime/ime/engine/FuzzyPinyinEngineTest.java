package com.shiyu.sime.ime.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class FuzzyPinyinEngineTest {

    @Test
    public void expandsUnOngInBothDirections() {
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("zhongguo")).contains("zhunguo"));
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("zhunguo")).contains("zhongguo"));
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("long")).contains("lun"));
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("lun")).contains("long"));
    }

    @Test
    public void t9UnOngVariantsMapBackToTheOriginalKeyLength() {
        FuzzyVariant zhongToZhun = null;
        for (FuzzyVariant v : FuzzyPinyinEngine.expandT9("94664")) {
            if ("9486".equals(v.value) && v.matchesTargetUnits("zhun", 0)) {
                zhongToZhun = v;
                break;
            }
        }
        assertTrue(zhongToZhun != null);
        assertEquals(5, zhongToZhun.mapConsumed(4));
        assertEquals("zhong", zhongToZhun.restoreUnits("zhun"));

        FuzzyVariant zhunToZhong = null;
        for (FuzzyVariant v : FuzzyPinyinEngine.expandT9("9486")) {
            if ("94664".equals(v.value) && v.matchesTargetUnits("zhong", 0)) {
                zhunToZhong = v;
                break;
            }
        }
        assertTrue(zhunToZhong != null);
        assertEquals(4, zhunToZhong.mapConsumed(5));
        assertEquals("zhun", zhunToZhong.restoreUnits("zhong"));
    }

    @Test
    public void nativeT9FallbackExcludesAlreadyNativeEnIngRules() {
        for (FuzzyVariant v : FuzzyPinyinEngine.expandT9Fallback("9464")) {
            assertFalse(v.ruleId.equals("en_to_eng"));
            assertFalse(v.ruleId.equals("eng_to_en"));
            assertFalse(v.ruleId.equals("in_to_ing"));
            assertFalse(v.ruleId.equals("ing_to_in"));
        }
    }

    private static Set<String> values(List<FuzzyVariant> variants) {
        Set<String> out = new HashSet<>();
        for (FuzzyVariant variant : variants) out.add(variant.value);
        return out;
    }

    @Test
    public void expandsEnEngInsideCompleteSyllables() {
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("henghao")).contains("henhao"));
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("henhao")).contains("henghao"));
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("engjiangchoubao"))
                .contains("enjiangchoubao"));
    }

    @Test
    public void expandsInIngInsideCompleteSyllables() {
        Set<String> variants = values(FuzzyPinyinEngine.expandPinyin("yinyulaoshi"));
        assertTrue(variants.contains("yingyulaoshi"));
        assertFalse(variants.contains("yinyuelaoshi"));
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("yingyu")).contains("yinyu"));
    }

    @Test
    public void doesNotApplyRulesToIllegalOrIncompleteSegmentation() {
        assertTrue(FuzzyPinyinEngine.expandPinyin("notapinyin").isEmpty());
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("hengh")).contains("henh"));
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("hengx")).contains("henx"));
    }

    @Test
    public void preservesExplicitSyllableSeparators() {
        assertTrue(values(FuzzyPinyinEngine.expandPinyin("heng'hao")).contains("hen'hao"));
    }

    @Test
    public void mapsT9VariantBackToOriginalDigitLength() {
        List<FuzzyVariant> variants = FuzzyPinyinEngine.expandT9("4364426");
        FuzzyVariant match = null;
        for (FuzzyVariant v : variants) if (v.value.equals("436426")) match = v;
        assertTrue(match != null);
        assertEquals(7, match.mapConsumed(6));
        assertEquals(4, match.mapConsumed(3));
        assertEquals(-1, match.mapConsumed(2));
    }

    @Test
    public void t9VariantRestoresOriginalPinyinUnits() {
        FuzzyVariant match = null;
        for (FuzzyVariant v : FuzzyPinyinEngine.expandT9("9464")) {
            if (v.value.equals("946") && v.matchesTargetUnits("yin", 0)) {
                match = v;
                break;
            }
        }
        assertTrue(match != null);
        assertEquals("ying", match.restoreUnits("yin"));
    }

    @Test
    public void t9SharedDigitQueryDoesNotRestoreTheWrongReading() {
        boolean foundXing = false;
        for (FuzzyVariant v : FuzzyPinyinEngine.expandT9("9464")) {
            if (v.value.equals("946") && v.matchesTargetUnits("xin", 0)) {
                foundXing = true;
                assertEquals("xing", v.restoreUnits("xin"));
                assertEquals("yin", v.restoreUnits("yin"));
            }
        }
        assertTrue(foundXing);
    }

    @Test
    public void t9VariantRestoresUnitsAfterFixedLetterPrefix() {
        FuzzyVariant match = null;
        for (FuzzyVariant v : FuzzyPinyinEngine.expandT9("9464")) {
            if (v.value.equals("946") && v.matchesTargetUnits("shi'yin'wei", 3)) {
                match = v;
                break;
            }
        }
        assertTrue(match != null);
        assertEquals("shi'ying'wei", match.restoreUnits("shi'yin'wei", 3));
    }

    @Test
    public void doesNotExpandAcrossExplicitT9SyllableBoundary() {
        assertFalse(values(FuzzyPinyinEngine.expandT9("4364'426")).isEmpty());
    }
}
