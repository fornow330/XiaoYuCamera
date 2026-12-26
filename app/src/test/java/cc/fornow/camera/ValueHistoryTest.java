package cc.fornow.camera;

import static org.junit.Assert.*;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.List;

/**
 * 输入历史：删一条必须真的删掉、而且不能被「最近兜底」又补回候选里。
 * 1.0.527 用户报「点叉号删不掉」，这里是这条链路的回归测试。
 */
@RunWith(RobolectricTestRunner.class)
public class ValueHistoryTest {

    private Context ctx() {
        return RuntimeEnvironment.getApplication();
    }

    @Test
    public void removeDeletesOnlyThatEntry() {
        Context c = ctx();
        ValueHistoryStore.clear(c, "content");
        ValueHistoryStore.record(c, "content", "外墙装饰层拆除");
        ValueHistoryStore.record(c, "content", "构造柱钢筋绑扎支模");
        ValueHistoryStore.record(c, "content", "构造柱");
        assertEquals(3, ValueHistoryStore.size(c, "content"));

        ValueHistoryStore.remove(c, "content", "外墙装饰层拆除");

        assertEquals(2, ValueHistoryStore.size(c, "content"));
        List<String> all = ValueHistoryStore.suggest(c, "content", "", 10);
        assertFalse(all.contains("外墙装饰层拆除"));
        assertTrue(all.contains("构造柱钢筋绑扎支模"));
        assertTrue(all.contains("构造柱"));
    }

    @Test
    public void removedEntryDoesNotComeBackFromFallback() {
        Context c = ctx();
        ValueHistoryStore.clear(c, "content");
        ValueHistoryStore.record(c, "content", "外墙装饰层拆除");
        ValueHistoryStore.record(c, "content", "构造柱钢筋绑扎支模");
        ValueHistoryStore.remove(c, "content", "外墙装饰层拆除");
        // 输入框里还留着被删的那句话时，按相似度查也不该再出现它
        List<String> got = ValueHistoryStore.suggest(c, "content", "外墙装饰层拆除", 3);
        assertFalse(got.contains("外墙装饰层拆除"));
    }

    @Test
    public void removeLastEntryLeavesEmpty() {
        Context c = ctx();
        ValueHistoryStore.clear(c, "unit");
        ValueHistoryStore.record(c, "unit", "中达安股份有限公司");
        ValueHistoryStore.remove(c, "unit", "中达安股份有限公司");
        assertEquals(0, ValueHistoryStore.size(c, "unit"));
        assertTrue(ValueHistoryStore.suggest(c, "unit", "", 5).isEmpty());
    }

    @Test
    public void recordDedupesAndMovesToTop() {
        Context c = ctx();
        ValueHistoryStore.clear(c, "area");
        ValueHistoryStore.record(c, "area", "创新中心3层18轴E轴");
        ValueHistoryStore.record(c, "area", "创新中心2层");
        ValueHistoryStore.record(c, "area", "创新中心3层18轴E轴");
        List<String> all = ValueHistoryStore.suggest(c, "area", "", 10);
        assertEquals(2, all.size());
        assertEquals("创新中心3层18轴E轴", all.get(0));
    }

    @Test
    public void clearEmptiesOnlyThatKey() {
        Context c = ctx();
        ValueHistoryStore.clear(c, "project");
        ValueHistoryStore.clear(c, "content");
        ValueHistoryStore.record(c, "project", "三峡杨家湾调度楼");
        ValueHistoryStore.record(c, "content", "构造柱");
        ValueHistoryStore.clear(c, "content");
        assertTrue(ValueHistoryStore.suggest(c, "content", "", 5).isEmpty());
        assertEquals(1, ValueHistoryStore.size(c, "project"));
    }
}
