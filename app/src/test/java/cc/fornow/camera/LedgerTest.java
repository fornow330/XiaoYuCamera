package cc.fornow.camera;

import static org.junit.Assert.*;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import java.util.List;

/**
 * 台账/签名/工程状态/样式包这几块新的纯逻辑回归。
 * 这些地方一旦算错，照片和册子上的码对不上、或者锁了工程还能拍，都是现场才发现的事。
 */
@RunWith(RobolectricTestRunner.class)
public class LedgerTest {

    private Context ctx() {
        return RuntimeEnvironment.getApplication();
    }

    /** 原文格式必须钉死：照片上的校验码和台账签名都按这一串算，动一个分隔符两边就全对不上 */
    @Test
    public void rawTextFormatIsStable() {
        assertEquals("1080x1920|2026.12.25 09:30:00|项目A|3号楼|主体|空鼓|监理",
                RecordStore.rawText(1080, 1920, "2026.12.25 09:30:00", "项目A", "3号楼", "主体", "空鼓", "监理"));
        // 空字段一律当空串，不能拼出 "null"
        assertEquals("800x600|2026.01.01 00:00:00|||||",
                RecordStore.rawText(800, 600, "2026.01.01 00:00:00", null, null, null, null, null));
    }

    /** 时间文本的格式和拍照时一致（yyyy.MM.dd HH:mm:ss），别让台账和照片印出两种写法 */
    @Test
    public void timeTextMatchesWatermarkFormat() {
        // 格式钉死成 yyyy.MM.dd HH:mm:ss（时区跟着系统走，所以只验格式）
        assertTrue(RecordStore.timeText(1766624700000L).matches("\\d{4}\\.\\d{2}\\.\\d{2} \\d{2}:\\d{2}:\\d{2}"));
        assertTrue(RecordStore.timeText(0).matches("\\d{4}\\.\\d{2}\\.\\d{2} \\d{2}:\\d{2}:\\d{2}"));
    }

    @Test
    public void codeIsDeterministicAndSensitive() {
        RecordStore.Rec a = new RecordStore.Rec();
        a.ts = 1766624700000L;
        a.w = 1080;
        a.h = 1920;
        a.project = "项目A";
        a.area = "3号楼";
        a.content = "主体";
        a.problem = "空鼓";
        a.unit = "监理";
        String c1 = RecordStore.computeCode(a);
        String c2 = RecordStore.computeCode(a);
        assertEquals("同一条记录两次算出来必须一样", c1, c2);
        assertTrue("码应该是 # + 8 位十六进制", c1.startsWith("#") && c1.length() == 9);
        a.problem = "裂缝";
        assertNotEquals("改了问题栏，码必须跟着变", c1, RecordStore.computeCode(a));
    }

    /** 没有尺寸（纯文字补录）不产码；有码但要跟记录里存的一致 */
    @Test
    public void consistencyChecksCodeAndSignature() {
        RecordStore.Rec r = new RecordStore.Rec();
        r.ts = 1766624700000L;
        r.w = 1200;
        r.h = 900;
        r.project = "P";
        r.area = "A";
        r.content = "C";
        r.unit = "U";
        assertEquals("纯文字补录没有码", "", RecordStore.computeCode(
                new RecordStore.Rec()));
        r.verify = RecordStore.computeCode(r);
        assertTrue("码对得上就是一致的", RecordStore.consistent(r));
        r.content = "C2";
        assertFalse("文字改过就该标不一致", RecordStore.consistent(r));
        // 没签名就是「未签名」：老记录和建不出密钥的机器都走这一支，不能被说成「已验真」
        r.sig = "";
        assertEquals(1, RecordStore.sigState(r));
    }

    /** 锁定/归档的工程必须挡拍摄；恢复正常后放行 */
    @Test
    public void lockedProjectBlocksShooting() {
        Context c = ctx();
        WmConfig cfg = WmConfig.load(c);
        cfg.project = "锁定测试";
        cfg.unit = "U";
        cfg.area = "A";
        ProjectStore.P p = ProjectStore.fromConfig(cfg, "锁定测试项目");
        ProjectStore.save(c, java.util.Arrays.asList(p));
        assertEquals("新建项目默认正常", ProjectStore.ST_NORMAL, ProjectStore.stateOf(c, cfg));
        assertEquals("正常时不该有拦截理由", "", ProjectStore.blockReason(c, cfg));

        assertTrue(ProjectStore.setState(c, cfg, ProjectStore.ST_LOCKED));
        assertEquals(ProjectStore.ST_LOCKED, ProjectStore.stateOf(c, cfg));
        assertTrue("锁定后必须给出理由", ProjectStore.blockReason(c, cfg).contains("锁定"));

        // 落盘要真的写下去，重进 App 还在
        List<ProjectStore.P> again = ProjectStore.load(c);
        assertEquals(ProjectStore.ST_LOCKED, again.get(0).state);

        assertTrue(ProjectStore.setState(c, cfg, ProjectStore.ST_ARCHIVED));
        assertTrue(ProjectStore.blockReason(c, cfg).contains("归档"));
        assertTrue(ProjectStore.setState(c, cfg, ProjectStore.ST_NORMAL));
        assertEquals("", ProjectStore.blockReason(c, cfg));
    }

    /** 样式包：打包出来的必须是真 zip，解包要能拿回样式 JSON 和说明 */
    @Test
    public void stylePackRoundTrip() throws Exception {
        Context c = ctx();
        WmConfig cfg = WmConfig.load(c);
        cfg.project = "包里项目";
        WmStyleStore.save(c, new java.util.ArrayList<>());
        byte[] zip = StylePack.build(c, cfg);
        assertNotNull(zip);
        assertTrue("打包结果要以 PK 开头", StylePack.isZip(zip));
        StylePack.R r = StylePack.unpack(zip);
        assertTrue("解包不能报错：" + r.err, r.err == null || r.err.isEmpty());
        assertNotNull("包里必须有水印样式.json", r.json);
        assertTrue("json 里要认得出是小羽水印的备份", r.json.contains("小羽水印相机"));

        // 不是 zip 的字节要老实报错，别当成包解开
        StylePack.R bad = StylePack.unpack("{\"a\":1}".getBytes("UTF-8"));
        assertNull(bad.json);
        assertNotNull(bad.err);
    }

    /** 项目列表带解析缓存后，返回的必须是独立副本：改了副本没 save，不能把缓存改脏 */
    @Test
    public void projectListReturnsIndependentCopies() {
        Context c = ctx();
        ProjectStore.P p = new ProjectStore.P();
        p.name = "缓存测试";
        p.project = "P";
        p.unit = "U";
        ProjectStore.save(c, java.util.Arrays.asList(p));
        java.util.List<ProjectStore.P> first = ProjectStore.load(c);
        first.get(0).state = ProjectStore.ST_LOCKED;
        first.get(0).name = "被改过的名字";
        java.util.List<ProjectStore.P> second = ProjectStore.load(c);
        assertEquals("改了副本没 save，重新读必须还是原样", ProjectStore.ST_NORMAL, second.get(0).state);
        assertEquals("缓存测试", second.get(0).name);
    }

    /**
     * 验签「技术性失败」不能算「内容被改过」。
     * 签名串坏了（手工改过、Base64 截断）、本机没有钥匙，这些情况必须回 -1（验不了），
     * 只有真正的验签失败才回 0 —— 否则台账详情会把一条完好的记录判成「✗ 内容被改过」。
     */
    @Test
    public void sealVerifyNeverAccusesOnTechnicalFailure() {
        assertEquals("空签名串：验不了", -1, SealKey.verify("abc|1|2", ""));
        assertEquals("坏 Base64：验不了", -1, SealKey.verify("abc|1|2", "!!!!not-base64!!!!"));
        assertEquals("长度不够：验不了", -1, SealKey.verify("abc|1|2", "AAAA"));
        byte[] junk = new byte[32];
        for (int i = 0; i < junk.length; i++) junk[i] = (byte) (i * 7 + 3);
        // 单测环境没有 AndroidKeyStore，本机签不出也验不了；这里的关键不是结果真假，
        // 而是「验不了」不能变成「被改过」（0）
        int v = SealKey.verify("abc|1|2",
                android.util.Base64.encodeToString(junk, android.util.Base64.NO_WRAP));
        assertNotEquals("验不了不能当成被改过", 0, v);
    }

    /** 保存照片前抓的笔画快照必须是深拷贝：后台烧标注时用户还在画，不能跟着变 */
    @Test
    public void drawLayerSnapshotIsDeepCopy() {
        DrawLayer dl = new DrawLayer(ctx());
        DrawLayer.Stroke s = new DrawLayer.Stroke();
        s.pts.add(new float[]{1f, 2f});
        s.width = 5f;
        dl.strokes().add(s);
        java.util.List<DrawLayer.Stroke> snap = dl.snapshot();
        assertEquals(1, snap.size());
        // 模拟主线程继续在原来这条笔画上加点
        s.pts.add(new float[]{9f, 9f});
        assertEquals("快照不能跟着原笔画变长", 1, snap.get(0).pts.size());
        assertEquals(1f, snap.get(0).pts.get(0)[0], 0.001f);
        assertEquals(5f, snap.get(0).width, 0.001f);
        // 清空原图层也不该把快照清掉
        dl.clearAll();
        assertEquals(1, snap.size());
    }

    /**
     * 同名同单位、区域不同的两个项目条：用户手工改过区域后，不能随便挑第一条去锁。
     * 以前宽匹配会命中列表里第一条，点「锁定」可能把另一个还在施工的工程锁掉。
     */
    @Test
    public void ambiguousProjectNeverLocksWrongOne() {
        Context c = ctx();
        ProjectStore.P a = new ProjectStore.P();
        a.name = "一号楼"; a.project = "杨家湾"; a.unit = "长电"; a.area = "一号楼"; a.state = ProjectStore.ST_NORMAL;
        ProjectStore.P b = new ProjectStore.P();
        b.name = "二号楼"; b.project = "杨家湾"; b.unit = "长电"; b.area = "二号楼"; b.state = ProjectStore.ST_NORMAL;
        ProjectStore.save(c, java.util.Arrays.asList(a, b));

        // 配置区域手工写成了别的文本：两条都不精确匹配，宽匹配有两条候选
        WmConfig cfg = new WmConfig();
        cfg.project = "杨家湾";
        cfg.unit = "长电";
        cfg.area = "一号楼 东侧";
        assertNull("有歧义时不能认成任何一条", ProjectStore.current(c, cfg));
        assertEquals("歧义时按正常处理，不阻塞拍摄", ProjectStore.ST_NORMAL, ProjectStore.stateOf(c, cfg));
        assertFalse("歧义时不许改状态，免得锁错工程",
                ProjectStore.setState(c, cfg, ProjectStore.ST_LOCKED));
        assertEquals("两条都必须保持原状态",
                ProjectStore.ST_NORMAL, ProjectStore.load(c).get(0).state);
        assertEquals(ProjectStore.ST_NORMAL, ProjectStore.load(c).get(1).state);
        assertTrue("歧义时不该报「不能拍」", ProjectStore.blockReason(c, cfg).isEmpty());

        // 唯一命中的情况照旧能锁
        cfg.area = "二号楼";
        assertTrue(ProjectStore.setState(c, cfg, ProjectStore.ST_LOCKED));
        assertEquals(ProjectStore.ST_LOCKED, ProjectStore.load(c).get(1).state);
    }
}
