package com.example.taczmeshloader.config;

import net.minecraftforge.common.ForgeConfigSpec;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * TML のクライアント設定（config/taczmeshloader-client.toml）。
 *
 * <p>ゲームを起動したままこのファイルを書き換えて保存すると、Forge が自動で読み直すので、
 * 再起動せずに描画方式を切り替えて見比べられる。</p>
 */
public final class TmlClientConfig {

    /** Accelerated Rendering（AR）使用時のメッシュの描き方 */
    public enum ArMode {
        /** メッシュの形を AR に保存して描く（最も軽い） */
        MESH,
        /** メッシュ銃では AR を止める（以前の方式） */
        OFF
    }

    private static final Logger LOGGER = LogManager.getLogger("TacZMeshLoader");

    public static final ForgeConfigSpec SPEC;
    private static final ForgeConfigSpec.EnumValue<ArMode> AR_MODE;
    private static final ForgeConfigSpec.EnumValue<ArMode> AR_MODE_WITH_SHADERS;
    private static final ForgeConfigSpec.BooleanValue RENDER_MESH_SHADOWS;
    private static final ForgeConfigSpec.BooleanValue AR_FOR_SCOPES;
    private static final ForgeConfigSpec.BooleanValue DEBUG_STATS;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        b.push("accelerated_rendering");
        AR_MODE = b.comment(
                        "How mesh guns are drawn when Accelerated Rendering is installed (no shader pack).",
                        "MESH = cache the mesh in AR (fastest), OFF = do not use AR for mesh guns (old behavior).")
                .defineEnum("arMode", ArMode.MESH);
        AR_MODE_WITH_SHADERS = b.comment(
                        "Same as arMode, but used while an Oculus shader pack is active.",
                        "MESH is safe as long as renderMeshShadows is false (mesh shadows can draw broken black spikes).")
                .defineEnum("arModeWithShaders", ArMode.MESH);
        AR_FOR_SCOPES = b.comment(
                        "Also use AR for scopes and sights in first person.",
                        "false = scopes/sights use the old stencil path (the gun itself still uses AR).")
                .define("arForScopes", false);
        b.pop();
        b.push("shaders");
        RENDER_MESH_SHADOWS = b.comment(
                        "Whether mesh parts cast shadows while a shader pack is active.",
                        "Set to false if shaders make mesh guns heavy (cube parts still cast shadows).")
                .define("renderMeshShadows", false);
        b.pop();
        b.push("debug");
        DEBUG_STATS = b.comment(
                        "Write rendering statistics of mesh guns to latest.log every 5 seconds.")
                .define("debugStats", true);
        b.pop();
        SPEC = b.build();
    }

    private static ArMode lastLogged = null;
    private static Boolean lastShader = null;

    private TmlClientConfig() {}

    /** シェーダーの影の描画中で、かつメッシュの影を描かない設定なら true */
    public static boolean skipMeshInThisShadowPass() {
        try {
            if (RENDER_MESH_SHADOWS.get()) return false;
        } catch (Throwable t) {
            return false;
        }
        return com.example.taczmeshloader.render.RenderStats.pass() == 1;
    }

    /** 一人称のスコープ・サイトも AR で描くか */
    public static boolean arForScopes() {
        try {
            return AR_FOR_SCOPES.get();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 計測ログを出すか */
    public static boolean debugStats() {
        try {
            return DEBUG_STATS.get();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 今の状況（シェーダーの有無）に応じた AR の描き方。設定がまだ読めない場合は MESH。 */
    public static ArMode currentArMode() {
        boolean shader;
        try {
            shader = com.tacz.guns.compat.oculus.OculusCompat.isUsingRenderPack();
        } catch (Throwable t) {
            shader = false;
        }
        ArMode mode;
        try {
            mode = shader ? AR_MODE_WITH_SHADERS.get() : AR_MODE.get();
        } catch (Throwable t) {
            mode = ArMode.MESH;
        }
        // 切り替わったことをログに残す（設定の読み直しが効いたかを latest.log で確認できる）
        if (mode != lastLogged || lastShader == null || lastShader != shader) {
            lastLogged = mode;
            lastShader = shader;
            LOGGER.info("[TacZMeshLoader] AR mode = {} (shader pack active = {})", mode, shader);
        }
        return mode;
    }
}
