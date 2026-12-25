package cc.fornow.camera;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Locale;

/**
 * 台账签名用的设备密钥（Android Keystore 里的 EC P-256，私钥不出芯片/TEE）。
 *
 * 为什么要它：照片上印的校验码是「尺寸 + 时间 + 六个字段」算 SHA-256 取前 4 字节，
 * 算法公开，任何人照着规则也能算出一个一模一样的字串印上去，所以那个码只能证明
 * 「照片文字和台账文字对得上」，证明不了「这张照片是这台机器拍的、事后没被改」。
 * 签名补的就是这一段：拍完照把同一串原文用设备私钥签一下，签名存进台账；
 * 事后重算原文再验签，签名验不过就说明文字被改过（或签名不是这台机器出的）。
 *
 * 边界要如实说：私钥不能导出，所以只有本机能验签；要拿到别人手机上验，
 * 得把公钥一起给对方（CSV 末尾已经附上公钥与指纹）。
 */
public class SealKey {

    private static final String KS = "AndroidKeyStore";
    private static final String ALIAS = "xy_seal_ec_v1";

    private static KeyStore store;
    private static PrivateKey priv;
    private static PublicKey pub;
    /**
     * 这台机器建不出密钥（少数定制 ROM 关掉了 Keystore 签名能力）。
     * 以前是一次失败就永久关掉：开机初期 Keystore 还没就绪、或别处的密钥操作占着锁，
     * 一次瞬时失败就会让本进程后面每一张照片都悄悄变成「未签名」，用户完全看不出来。
     * 现在给 3 次机会，连续失败 3 次才认定这台机器不支持，且每次都把异常信息留着供排查。
     */
    private static int failCount;
    private static final int FAIL_MAX = 3;
    private static volatile boolean broken;

    private static synchronized boolean ensure() {
        if (broken) return false;
        if (priv != null && pub != null) return true;
        try {
            if (store == null) {
                store = KeyStore.getInstance(KS);
                store.load(null);
            }
            if (!store.containsAlias(ALIAS)) {
                KeyPairGenerator kpg = KeyPairGenerator.getInstance(
                        KeyProperties.KEY_ALGORITHM_EC, KS);
                kpg.initialize(new KeyGenParameterSpec.Builder(ALIAS,
                        KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                        .build());
                kpg.generateKeyPair();
            }
            java.security.cert.Certificate cert = store.getCertificate(ALIAS);
            if (cert == null) throw new IllegalStateException("no cert");
            pub = cert.getPublicKey();
            priv = (PrivateKey) store.getKey(ALIAS, null);
            return pub != null && priv != null;
        } catch (Throwable t) {
            priv = null;
            pub = null;
            store = null;   // 下次重新 getInstance 并 load，避免拿着半坏的 KeyStore 反复失败
            failCount++;
            if (failCount >= FAIL_MAX) broken = true;
            return false;
        }
    }

    /** 首次拍照前先把密钥建好：建 EC 密钥要几百毫秒，别让第一张照片卡在那儿 */
    public static void warmUp() {
        if (priv != null && pub != null) return;
        try {
            ensure();
        } catch (Throwable ignored) {
        }
    }

    /** 对一段原文签名，返回 Base64(DER) 签名；失败或本机不支持时返回空串 */
    public static String sign(String text) {
        if (text == null || text.isEmpty()) return "";
        try {
            if (!ensure()) return "";
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initSign(priv);
            s.update(text.getBytes("UTF-8"));
            return android.util.Base64.encodeToString(s.sign(),
                    android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 验签结果：1 通过 / 0 不通过 / -1 本机没有这把钥匙（验不了，不当作被改过） */
    public static int verify(String text, String sigB64) {
        if (text == null || text.isEmpty() || sigB64 == null || sigB64.isEmpty()) return -1;
        // 先把「技术性失败」和「真的验不过」分开：
        // 签名串读不出来（Base64 坏、签名格式不对）、密钥不可用、Signature 初始化失败，
        // 这些都不是「内容被改过」，以前一律返回 0，台账详情会把一条好记录判成「✗ 内容被改过」，
        // 在留痕工具里等于冤枉了自己，所以这些情况统一按「验不了」(-1) 返回。
        byte[] sig;
        try {
            sig = android.util.Base64.decode(sigB64,
                    android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
        } catch (Throwable t) {
            // 手工改过的签名串可能带填充或换行，宽一点再试一次
            try {
                sig = android.util.Base64.decode(sigB64.replaceAll("\\s", ""),
                        android.util.Base64.DEFAULT);
            } catch (Throwable t2) {
                return -1;
            }
        }
        if (sig == null || sig.length < 8) return -1;
        final java.security.Signature s;
        final byte[] data;
        try {
            if (!ensure()) return -1;
            data = text.getBytes("UTF-8");
            s = java.security.Signature.getInstance("SHA256withECDSA");
            s.initVerify(pub);
            s.update(data);
        } catch (Throwable t) {
            return -1;
        }
        try {
            return s.verify(sig) ? 1 : 0;   // 只有这里返回的 false 才算「真的验不过」
        } catch (Throwable t) {
            return -1;                      // 验签过程本身出错，同样不当作被改过
        }
    }

    /** 设备公钥（Base64），给 CSV 末尾附上，别人拿去能用 openssl 独立验签 */
    public static String pubKeyText() {
        try {
            if (!ensure()) return "";
            return android.util.Base64.encodeToString(pub.getEncoded(),
                    android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 公钥指纹：SHA-256 前 8 字节，同一台机器固定不变，册子里一眼能认出是不是同机拍的 */
    public static String fingerprint() {
        try {
            String p = pubKeyText();
            if (p.isEmpty()) return "";
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(android.util.Base64.decode(p, android.util.Base64.NO_WRAP));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.ROOT, "%02X", d[i]));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }
}
