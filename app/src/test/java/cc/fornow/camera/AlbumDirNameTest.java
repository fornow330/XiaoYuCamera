package cc.fornow.camera;

import static org.junit.Assert.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/**
 * 相簿子目录名：照片和视频都用这一份规则，两边落到同一个目录。
 * 以前两处各写一份，正则/截断稍有出入就会分成两个目录。
 */
@RunWith(RobolectricTestRunner.class)
public class AlbumDirNameTest {

    @Test
    public void cutsAtBracket() {
        assertEquals("宜昌市安置房项目", UiKit.albumDirName("宜昌市安置房项目（二期）", 14));
        assertEquals("A标段", UiKit.albumDirName("A标段(3号楼)", 14));
        // 括号在开头时整串保留（与旧实现口径一致）
        assertEquals("（二期）", UiKit.albumDirName("（二期）", 14));
    }

    @Test
    public void stripsIllegalCharsAndWhitespace() {
        assertEquals("3号楼2层", UiKit.albumDirName(" 3号楼/2层\n", 14));
        // 文件系统非法字符与制表符一个都不能留
        assertEquals("abcdefghi", UiKit.albumDirName("a:b*c?d\"e<f>g|h\ti", 14));
    }

    @Test
    public void truncatesByCodePointNotChar() {
        // 8 个 emoji 各占两个 char：按 char 截 14 会劈开第 7 个，变成乱码
        String emoji = "😀😀😀😀😀😀😀😀";
        String got = UiKit.albumDirName(emoji, 6);
        assertEquals("😀😀😀😀😀😀", got);
        assertEquals(6, got.codePointCount(0, got.length()));
    }

    @Test
    public void emptyAndNullAreEmpty() {
        assertEquals("", UiKit.albumDirName(null, 14));
        assertEquals("", UiKit.albumDirName("", 14));
        assertEquals("", UiKit.albumDirName("   ", 14));
    }
}
