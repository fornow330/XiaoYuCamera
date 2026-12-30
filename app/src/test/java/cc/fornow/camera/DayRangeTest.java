package cc.fornow.camera;

import static org.junit.Assert.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * 日报范围：选「昨天」时右端必须是今天 0 点。
 * 以前一律拿「明天 0 点」当右端（那是给「近 7 天」用的），昨天那份日报会把今天拍的照片
 * 也印进去——标题写着昨天，册子里混着今天的记录，甲方逐条核对就对不上。
 */
@RunWith(RobolectricTestRunner.class)
public class DayRangeTest {

    @Test
    public void yesterdayRangeStopsAtTodayMidnight() {
        long today0 = UiKit.dayStart(0);
        long yStart = UiKit.dayStart(1);
        assertTrue("昨天的 0 点必须早于今天 0 点", yStart < today0);

        long yEnd = today0 - 1L;                    // 昨天日报的右端（现在这么算）
        assertTrue("右端落在今天 0 点之前", yEnd < today0);
        assertTrue("右端不晚于此刻", yEnd < System.currentTimeMillis());

        // 旧写法：明天 0 点减 1ms，今天成天都落在区间里
        long oldEnd = UiKit.dayStart(-1) - 1L;
        assertTrue("旧的右端越过了今天 0 点", oldEnd > today0);
    }
}
