package com.example.taczmeshloader.compat.modmenu;

import com.example.taczmeshloader.config.TmlConfigScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/**
 * Mod Menu 連携（任意）。
 *
 * <p>fabric.mod.json の "modmenu" エントリーポイントから、Mod Menu が入っているときだけ
 * 読み込まれる。Mod Menu が入っていない環境ではこのクラスは一切使われないので、
 * Mod Menu は必須にならない。</p>
 */
public class TmlModMenuIntegration implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return TmlConfigScreen::new;
    }
}
