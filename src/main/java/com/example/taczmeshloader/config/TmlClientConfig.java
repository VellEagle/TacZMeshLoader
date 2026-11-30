package com.example.taczmeshloader.config;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

/**
 * TML のクライアント設定（config/taczmeshloader-client.properties）。
 *
 * <p>Forge 1.20.1 版は Forge の設定機能（toml）を使うが、このプラットフォームでは
 * 追加の前提 MOD を増やさないよう、シンプルな properties 形式のファイルを自前で読む。
 * ゲームを起動したままファイルを書き換えて保存すると、1 秒以内に自動で読み直す。</p>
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
    private static final Path FILE = Paths.get("config", "taczmeshloader-client.properties");

    // ---- 標準値（Forge 1.20.1 版と同じ。シェーダー使用時も AR で描き、メッシュの影は描かない） ----
    private static volatile ArMode arMode = ArMode.MESH;
    private static volatile ArMode arModeWithShaders = ArMode.MESH;
    private static volatile boolean arForScopes = false;
    private static volatile boolean renderMeshShadows = false;
    private static volatile boolean debugStats = true;

    private static long lastCheck = 0L;
    private static long lastModified = Long.MIN_VALUE;

    private static ArMode lastLogged = null;
    private static Boolean lastShader = null;

    private TmlClientConfig() {}

    /** 1 秒に 1 回だけ、ファイルが変わっていたら読み直す（描画スレッドから呼ばれる） */
    private static void refresh() {
        long now = System.currentTimeMillis();
        if (now - lastCheck < 1000L) return;
        lastCheck = now;
        try {
            if (!Files.exists(FILE)) {
                writeDefaults();
            }
            long modified = Files.getLastModifiedTime(FILE).toMillis();
            if (modified == lastModified) return;
            lastModified = modified;

            Properties p = new Properties();
            try (Reader r = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
                p.load(r);
            }
            arMode = parseMode(p.getProperty("arMode"), ArMode.MESH);
            arModeWithShaders = parseMode(p.getProperty("arModeWithShaders"), ArMode.MESH);
            arForScopes = parseBool(p.getProperty("arForScopes"), false);
            renderMeshShadows = parseBool(p.getProperty("renderMeshShadows"), false);
            debugStats = parseBool(p.getProperty("debugStats"), true);
            LOGGER.info("[TacZMeshLoader] Config loaded: arMode={} arModeWithShaders={} arForScopes={} renderMeshShadows={} debugStats={}",
                    arMode, arModeWithShaders, arForScopes, renderMeshShadows, debugStats);
        } catch (Throwable t) {
            LOGGER.warn("[TacZMeshLoader] Failed to read {}: {}", FILE, t.toString());
        }
    }

    private static void writeDefaults() throws Exception {
        writeFile(ArMode.MESH, ArMode.MESH, false, false, true);
    }

    /** 説明コメント付きで設定ファイルを書き出す（初回作成時と、設定画面で保存したとき） */
    private static void writeFile(ArMode mode, ArMode modeShaders, boolean scopes,
                                  boolean shadows, boolean stats) throws Exception {
        Files.createDirectories(FILE.getParent());
        String text = String.join("\n",
                "# TacZ Mesh Loader client settings. Changes are applied while the game is running.",
                "# You can also edit these from the Mod Menu config screen (Fabric).",
                "#",
                "# How mesh guns are drawn when Accelerated Rendering is installed (no shader pack).",
                "# MESH = cache the mesh in AR (fastest), OFF = do not use AR for mesh guns (old behavior).",
                "arMode=" + mode.name(),
                "# Same as arMode, but used while a shader pack is active.",
                "# MESH is safe as long as renderMeshShadows is false (mesh shadows can draw broken black spikes).",
                "arModeWithShaders=" + modeShaders.name(),
                "# Also use AR for scopes and sights in first person (false = old stencil path; the gun itself still uses AR).",
                "arForScopes=" + scopes,
                "# Whether mesh parts cast shadows while a shader pack is active.",
                "renderMeshShadows=" + shadows,
                "# Write rendering statistics of mesh guns to latest.log every 5 seconds.",
                "debugStats=" + stats,
                "");
        try (Writer w = Files.newBufferedWriter(FILE, StandardCharsets.UTF_8)) {
            w.write(text);
        }
    }

    // ---- 設定画面（Mod Menu）用：今の値を読む ----
    public static ArMode getArMode()            { refreshNow(); return arMode; }
    public static ArMode getArModeWithShaders() { refreshNow(); return arModeWithShaders; }
    public static boolean getArForScopes()      { refreshNow(); return arForScopes; }
    public static boolean getRenderMeshShadows(){ refreshNow(); return renderMeshShadows; }
    public static boolean getDebugStats()       { refreshNow(); return debugStats; }

    /** 1 秒待ちを無視して、すぐにファイルの内容を確認する（設定画面を開いたとき用） */
    private static void refreshNow() {
        lastCheck = 0L;
        refresh();
    }

    /**
     * 設定画面で決めた値をすぐ反映し、ファイルにも保存する。
     * ファイルの書き込みに失敗しても、ゲーム中の値は変わる（次回起動時は元に戻る）。
     */
    public static void applyAndSave(ArMode mode, ArMode modeShaders, boolean scopes,
                                    boolean shadows, boolean stats) {
        arMode = mode;
        arModeWithShaders = modeShaders;
        arForScopes = scopes;
        renderMeshShadows = shadows;
        debugStats = stats;
        try {
            writeFile(mode, modeShaders, scopes, shadows, stats);
            // 自分で書いたファイルを「変更された」と思って読み直さないようにする
            lastModified = Files.getLastModifiedTime(FILE).toMillis();
            lastCheck = System.currentTimeMillis();
            LOGGER.info("[TacZMeshLoader] Config saved: arMode={} arModeWithShaders={} arForScopes={} renderMeshShadows={} debugStats={}",
                    arMode, arModeWithShaders, arForScopes, renderMeshShadows, debugStats);
        } catch (Throwable t) {
            LOGGER.warn("[TacZMeshLoader] Failed to save {}: {}", FILE, t.toString());
        }
    }

    private static ArMode parseMode(String v, ArMode def) {
        if (v == null) return def;
        try {
            return ArMode.valueOf(v.trim().replace("\"", "").toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return def;
        }
    }

    private static boolean parseBool(String v, boolean def) {
        if (v == null) return def;
        String s = v.trim().replace("\"", "").toLowerCase(java.util.Locale.ROOT);
        if (s.equals("true")) return true;
        if (s.equals("false")) return false;
        return def;
    }

    /** シェーダーの影の描画中で、かつメッシュの影を描かない設定なら true */
    public static boolean skipMeshInThisShadowPass() {
        refresh();
        if (renderMeshShadows) return false;
        return com.example.taczmeshloader.render.RenderStats.pass() == 1;
    }

    /** 一人称のスコープ・サイトも AR で描くか */
    public static boolean arForScopes() {
        refresh();
        return arForScopes;
    }

    /** 計測ログを出すか */
    public static boolean debugStats() {
        refresh();
        return debugStats;
    }

    /** 今の状況（シェーダーの有無）に応じた AR の描き方 */
    public static ArMode currentArMode() {
        refresh();
        boolean shader;
        try {
            shader = com.tacz.guns.compat.iris.IrisCompat.isUsingRenderPack();
        } catch (Throwable t) {
            shader = false;
        }
        ArMode mode = shader ? arModeWithShaders : arMode;
        if (mode != lastLogged || lastShader == null || lastShader != shader) {
            lastLogged = mode;
            lastShader = shader;
            LOGGER.info("[TacZMeshLoader] AR mode = {} (shader pack active = {})", mode, shader);
        }
        return mode;
    }
}
