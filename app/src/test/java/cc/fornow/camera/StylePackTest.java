package cc.fornow.camera;

import static org.junit.Assert.*;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.io.ByteArrayOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 水印样式包解包：包里可能混着别的 .json（别家工具打的 version.json 之类），
 * 必须认「水印样式.json」，不能抓到第一个 .json 就当样式导入。
 */
@RunWith(RobolectricTestRunner.class)
public class StylePackTest {

    private static byte[] zip(String[][] entries) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bo)) {
            for (String[] e : entries) {
                z.putNextEntry(new ZipEntry(e[0]));
                z.write(e[1].getBytes("UTF-8"));
                z.closeEntry();
            }
        }
        return bo.toByteArray();
    }

    @Test
    public void unpackPrefersNamedStyleJson() throws Exception {
        String styles = "{\"styles\":[{\"name\":\"现场通用\"}],\"current\":{\"name\":\"现场通用\"}}";
        byte[] data = zip(new String[][]{
                {"version.json", "{\"versionCode\":516}"},
                {"水印样式.json", styles},
                {"导入说明.txt", "说明"},
        });
        StylePack.R r = StylePack.unpack(data);
        assertNull(r.err);
        assertEquals(styles, r.json);
    }

    @Test
    public void unpackFallsBackToFirstStylesLookingJson() throws Exception {
        // 老包里样式文件改了名：没有 styles 键的 json 不算，找到一个真有 styles 的才认
        String styles = "{\"styles\":[]}";
        byte[] data = zip(new String[][]{
                {"version.json", "{\"versionCode\":516}"},
                {"备份.json", styles},
        });
        StylePack.R r = StylePack.unpack(data);
        assertNull(r.err);
        assertEquals(styles, r.json);
    }

    @Test
    public void unpackWithoutAnyStyleJsonReportsMissing() throws Exception {
        byte[] data = zip(new String[][]{{"version.json", "{\"versionCode\":516}"}});
        StylePack.R r = StylePack.unpack(data);
        assertNull(r.json);
        assertEquals("包里没有水印样式.json", r.err);
    }

    @Test
    public void unpackRejectsNonZip() {
        StylePack.R r = StylePack.unpack("不是包".getBytes());
        assertEquals("不是 zip", r.err);
        assertNull(r.json);
    }
}
