package com.example.taczmeshloader.tacz;

import com.example.taczmeshloader.core.PolyMeshModel;
import com.example.taczmeshloader.api.IPolyMeshBone;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import com.tacz.guns.client.model.IFunctionalRenderer;
import com.tacz.guns.client.model.GunModelConstant;
import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.client.animation.AnimationListener;
import com.tacz.guns.api.client.animation.ObjectAnimationChannel;
import com.tacz.guns.client.model.bedrock.BedrockPart;
import com.tacz.guns.client.model.listener.model.ModelAdditionalMagazineListener;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Optional;
import java.util.List;
import java.util.stream.Collectors;

public class TaczPolyMeshGunModel extends com.tacz.guns.client.model.BedrockGunModel {

    /**
     * 【AR 対応】true にすると、メッシュ銃を Accelerated Rendering（AR）に載せる
     * （スコープ付きも含む。インベントリ画面などの GUI 表示中は除く）。
     * false で元の動作（メッシュ銃は常に AR を止める）に戻る。
     */
    private static final boolean AR_TEST_ENABLED = true;

    private PolyMeshModel polyMeshModel;
    private ResourceLocation cachedTexture = null;
    private List<IPolyMeshBone> cachedRootChildren = null;
    /** LODモデル用にテクスチャを固定する場合にセット。nullなら通常通りTimelessAPIから取得。 */
    private ResourceLocation overrideTexture = null;
    /**
     * MAG_NORMAL_NODE 配下に poly_mesh があるかどうかのキャッシュ（loadPolyMesh 時に確定）。
     * additional_magazine のメッシュ描画要否判定に使う。
     */
    private boolean cachedHasMagMesh = false;
    /**
     * additional_magazine ボーン自体に poly_mesh があるかどうかのキャッシュ。
     * MAG_ADDITIONAL_NODE サブツリーに直接メッシュを持つ場合の判定に使う。
     */
    private boolean cachedHasAdditionalMagMesh = false;

    private static final org.apache.logging.log4j.Logger MESH_LOG =
            org.apache.logging.log4j.LogManager.getLogger("MeshyLoader");

    public TaczPolyMeshGunModel(
            com.tacz.guns.client.resource.pojo.model.BedrockModelPOJO pojo,
            com.tacz.guns.client.resource.pojo.model.BedrockVersion version) {
        super(pojo, version);
    }

    /**
     * 【TacZ Refabricated 1.2.0 対応】上書きする render を「最終的に必ず通る」11 引数版に変更。
     *
     * <p>TacZ 1.2.0 では BedrockGunModel.render に描画先バッファ（MultiBufferSource）を
     * 受け取る版が追加され、古い 6 引数版を含む全ての render がこの 11 引数版に
     * 集約されるようになった。一人称描画はこの新しい版を直接呼ぶため、以前のように
     * 6 引数版だけを上書きしていると TML の処理が一度も呼ばれず、
     * メッシュのみの銃が完全に消えていた。</p>
     *
     * <p>また、描画先も TacZ から渡されたバッファを使う（一人称＋Iris 時は
     * Iris の手部用バッファが渡される）。</p>
     */
    @Override
    public void render(PoseStack poseStack, ItemStack stack, ItemDisplayContext transformType,
                       RenderType renderType, int light, int overlay,
                       float red, float green, float blue, float alpha,
                       MultiBufferSource bufferSource) {
        if (!this.hasPolyMesh()) {
            super.render(poseStack, stack, transformType, renderType, light, overlay, red, green, blue, alpha, bufferSource);
            return;
        }
        if (this.cachedTexture == null) {
            if (this.overrideTexture != null) {
                this.cachedTexture = this.overrideTexture;
            } else {
                com.tacz.guns.api.TimelessAPI.getGunDisplay(stack).ifPresent(display -> this.cachedTexture = display.getModelTexture());
            }
        }
        if (this.cachedTexture == null) {
            super.render(poseStack, stack, transformType, renderType, light, overlay, red, green, blue, alpha, bufferSource);
            return;
        }

        int safeLight = light;
        int safeOverlay = overlay;

        // インベントリのプレイヤープレビュー（ドール表示）など、GUI 画面が開いている
        // 状態では VBO 直接描画が正しく表示されないことが実機で確認されているため、
        // その場合は VBO を無効化する。「メニューが開いているか」ではなく、実際に
        // GUI 描画（Screen#render()）が実行されている「瞬間」だけを検出する。
        final boolean isGuiLike = com.example.taczmeshloader.render.ScreenRenderTracker.isRenderingScreen();
        // 【TacZ 1.2.0 サーマル対応】サーマルスコープ使用中は、TacZ がエンティティの描画バッファを
        // ThermalBuffers で包んで熱画像用に頂点を写し取る。VBO で直接描くとこれを通らず
        // 熱画像にメッシュ銃が写らないため、その間だけ通常の描画経路（バッファ経由）で描く。
        final boolean useVBO = !isGuiLike
                && !(bufferSource instanceof com.tacz.guns.client.renderer.scope.ScopeThermalRenderer.ThermalBuffers);

        Minecraft mc2 = Minecraft.getInstance();
        // 描画先は TacZ から渡されたバッファ（bufferSource 引数）をそのまま使う

        if (cachedHasAdditionalMagMesh) {
            polyMeshModel.setExcludeSubtree(GunModelConstant.MAG_ADDITIONAL_NODE);
        } else {
            polyMeshModel.clearExcludeSubtree();
        }

        // ---------- AR (Accelerated Rendering) との関わり方 ----------
        //
        // 長期にわたる調査の結果、AR のレイヤー機構（setRenderLayer /
        // setRenderBeforeFunction による遅延実行）を介して poly_mesh の
        // 描画とキューブボディの AR 加速を部分的に協調させようとする試みは、
        // TacZ 本体側の内部処理（スコープのレンズ内容・ステンシル書き込みの
        // 遅延実行）との順序整合性を静的な解析だけで保証することができず、
        // スコープのレンズが真っ黒になる不具合・poly_mesh のアニメーションが
        // フリーズする不具合・Iris (Fabric) 環境での FPS 異常など、
        // 繰り返し深刻な不具合を引き起こすことが判明した。
        //
        // そのため方針を転換し、AR が有効な場合は、このメッシュ銃の描画全体
        // （キューブボディ・poly_mesh の両方）を AR の介入対象から完全に外す。
        // AR が有効な間だけ一時的に無効化し、AR が全く導入されていない場合と
        // 完全に同じコードパス（常に非加速）で描画する。
        //
        // トレードオフ: メッシュ銃はキューブボディも含めて AR 加速の恩恵を
        // 受けられなくなる。しかし AR とレイヤー機構経由で協調させようとする
        // ことに起因する不具合の再発を避けるため、確実な動作を優先する。
        // （なお、MeshyLoader が一切関与しない純粋なキューブオンリーの銃は
        // これまで通り正常に AR 加速される。）
        // ARCompat.disableAcceleration()/resetAcceleration() は内部で LOADED
        // (mod導入有無、クラスロード時に一度だけ判定済みのstatic boolean) を
        // チェックしてから何もしないか push/pop するだけなので、事前に
        // shouldAccelerate() で「今アクセラレートされているか」を判定してから
        // 呼び分ける必要はない。無条件に呼んでも安全な上、shouldAccelerate()
        // 自体の判定コスト（config参照を含む可能性がある）を毎フレーム
        // 支払わずに済む。
        // 【AR 対応】AR が使える場面では AR を止めずに描く（Forge 1.20.1 版からの移植）。
        // TacZ 本体は AR 使用時、描画が後回しになることを前提に、スコープのステンシル処理を
        // 「レイヤー」（-943〜-940）と「レイヤーの直前・直後の処理」で後からまとめて行う。
        // AR 使用中は、メッシュを TacZ のキューブと同じレイヤーに入れて、ステンシル処理を TacZ に合わせる
        // （renderWithAccelerated / renderAccelerated を参照）。
        // AR_TEST_ENABLED を false にすると、元の動作（メッシュ銃は常に AR を止める）に戻る。
        if (AR_TEST_ENABLED && !isGuiLike && alpha >= 1.0F
                && com.example.taczmeshloader.config.TmlClientConfig.currentArMode() != com.example.taczmeshloader.config.TmlClientConfig.ArMode.OFF
                && com.tacz.guns.compat.ar.ARCompat.shouldAccelerate()) {
            renderWithAccelerated(poseStack, stack, transformType, renderType, light, overlay,
                    red, green, blue, alpha, bufferSource);
            return;
        }
        com.tacz.guns.compat.ar.ARCompat.disableAcceleration();
        try {
            poseStack.pushPose();
            super.render(poseStack, stack, transformType, renderType, light, overlay, red, green, blue, alpha, bufferSource);

            final ItemStack scopeItem = getCurrentAttachmentItem().get(com.tacz.guns.api.item.attachment.AttachmentType.SCOPE);
            final com.tacz.guns.api.item.IAttachment iAttachment = com.tacz.guns.api.item.IAttachment.getIAttachmentOrNull(scopeItem);
            final boolean hasScope = scopePosPath != null && scopeItem != null && !scopeItem.isEmpty();

            if (!isGuiLike) {
                mc2.gameRenderer.lightTexture().turnOnLightLayer();
            }
            // ==================== [FIX] ステンシル(レンズ穴)描画は一人称視点でのみ ====================
            // 経緯: プロファイル計測の結果、シェーダー(Iris)有効時にスコープ越しでFPSが大幅に
            // 低下する不具合の主因がここだった。TaczPolyMeshAttachmentModel(スコープ側)は
            // 元々 transformType.firstPerson() で一人称の時だけステンシル処理をするようゲート
            // されていたため、Irisのシャドウパス(影生成用の描画。一人称扱いにはならない)では
            // 正しくスキップされていた。しかしこちら(銃本体側)の同じステンシル処理には、この
            // ゲートが無かったため、シャドウパスでも毎回律儀に実行されてしまっていた。
            // 「レンズ穴からスコープの中身が見える」という視覚効果は一人称視点でしか意味を
            // 持たないため、それ以外(影生成・三人称等)では単純に通常描画へフォールバックする。
            final boolean isFirstPersonView = transformType.firstPerson();
            // ==================== [FIX2] シャドウパス中はpoly_mesh描画自体を丸ごとスキップ ====================
            // 経緯: [FIX]でステンシル部分はシャドウパス中スキップするようにしたが、プロファイル
            // 計測の結果、ステンシルを使わない通常のVBO描画(renderPolyMeshNormal等)自体も
            // シャドウパス中に毎回実行されており、これがまだ無視できないコストだった。
            // 影の形状はシャドウキャスト用にキューブボディ(super.renderで既に描画済み)だけで
            // 十分であり、poly_meshの細かい形状が影に反映されなくても実用上問題ない。
            // そのため、シャドウパス中はこのブロック全体を丸ごとスキップする。
            // (com.tacz.guns.compat.iris.IrisCompat.isRenderShadow() は内部でIris未導入なら
            // 即 false を返すので、Iris無し環境やシャドウパス以外への影響はない)
            final boolean isRenderingShadowPass = com.tacz.guns.compat.iris.IrisCompat.isRenderShadow();
            if (isRenderingShadowPass) {
                // 何もしない: super.render() のキューブボディで十分
            } else if (hasScope && iAttachment != null && isFirstPersonView) {
                if (scopePosPath != null) {
                    poseStack.pushPose();
                    for (com.tacz.guns.client.model.bedrock.BedrockPart p : scopePosPath) {
                        p.translateAndRotateAndScale(poseStack);
                    }
                    // 【TacZ 1.2.0 対応】旧 6 引数版 renderAttachment は削除されたため、
                    // アタッチメント種別と描画先バッファを渡す新しい版を使う。
                    // 【TacZ 1.2.0 新スコープレンズ対応】この描き直しはステンシルを作り直すためだけのもの。
                    // TacZ 1.2.0 はスコープを描くたびにレンズを記録するため、そのままだとレンズ効果
                    // （歪み・縁の暗さ・暗視・サーマル）が 2 回重ねがけされる。描き直しの間だけ
                    // レンズの記録を止める（ScopeLensRendererMixin）。1 回目の記録はそのまま使われる。
                    reRenderingScope = true;
                    try {
                        com.tacz.guns.client.model.functional.AttachmentRender.renderAttachment(
                                scopeItem, getCurrentGunItem(), com.tacz.guns.api.item.attachment.AttachmentType.SCOPE,
                                poseStack, transformType, safeLight, safeOverlay, bufferSource);
                    } finally {
                        reRenderingScope = false;
                    }
                    poseStack.popPose();
                }
                java.util.Optional<com.tacz.guns.client.resource.index.ClientAttachmentIndex> attachmentIndex =
                        com.tacz.guns.api.TimelessAPI.getClientAttachmentIndex(iAttachment.getAttachmentId(scopeItem));
                final boolean[] stencilUsed = {false};
                attachmentIndex.ifPresent(index -> {
                    // 【TacZ 1.2.0 対応】TacZ 1.2.0 は「長筒スコープ（scope のみ）」用の
                    // GL_EQUAL 0 の分岐を廃止し、scope なら常に GL_GREATER 127 を使うよう
                    // 変更したため、銃本体のキューブと同じ条件にそろえる。
                    if (index.isScope()) {
                        com.tacz.guns.util.RenderHelper.enableItemEntityStencilTest();
                        com.mojang.blaze3d.systems.RenderSystem.stencilFunc(org.lwjgl.opengl.GL11.GL_GREATER, 127, 0xFF);
                        stencilUsed[0] = true;
                    }
                });
                com.mojang.blaze3d.systems.RenderSystem.stencilOp(
                        org.lwjgl.opengl.GL11.GL_KEEP, org.lwjgl.opengl.GL11.GL_KEEP, org.lwjgl.opengl.GL11.GL_KEEP);
                renderPolyMeshWithStencil(poseStack, bufferSource, cachedTexture, safeLight, safeOverlay, useVBO);
                if (stencilUsed[0]) {
                    com.tacz.guns.util.RenderHelper.disableItemEntityStencilTest();
                }
                com.mojang.blaze3d.systems.RenderSystem.clearStencil(0);
                com.mojang.blaze3d.systems.RenderSystem.clear(org.lwjgl.opengl.GL11.GL_STENCIL_BUFFER_BIT, Minecraft.ON_OSX);
            } else if (hasScope && iAttachment != null) {
                // 一人称以外(シャドウパス・三人称など): スコープ本体の見た目(位置・向き)は
                // 引き続き正しく描画しつつ、重いステンシル処理はスキップする。
                if (scopePosPath != null) {
                    poseStack.pushPose();
                    for (com.tacz.guns.client.model.bedrock.BedrockPart p : scopePosPath) {
                        p.translateAndRotateAndScale(poseStack);
                    }
                    // 【TacZ 1.2.0 対応】旧 6 引数版 renderAttachment は削除されたため、
                    // アタッチメント種別と描画先バッファを渡す新しい版を使う。
                    // 【TacZ 1.2.0 新スコープレンズ対応】この描き直しはステンシルを作り直すためだけのもの。
                    // TacZ 1.2.0 はスコープを描くたびにレンズを記録するため、そのままだとレンズ効果
                    // （歪み・縁の暗さ・暗視・サーマル）が 2 回重ねがけされる。描き直しの間だけ
                    // レンズの記録を止める（ScopeLensRendererMixin）。1 回目の記録はそのまま使われる。
                    reRenderingScope = true;
                    try {
                        com.tacz.guns.client.model.functional.AttachmentRender.renderAttachment(
                                scopeItem, getCurrentGunItem(), com.tacz.guns.api.item.attachment.AttachmentType.SCOPE,
                                poseStack, transformType, safeLight, safeOverlay, bufferSource);
                    } finally {
                        reRenderingScope = false;
                    }
                    poseStack.popPose();
                }
                renderPolyMeshNormal(poseStack, bufferSource, cachedTexture, safeLight, safeOverlay, useVBO);
            } else {
                renderPolyMeshNormal(poseStack, bufferSource, cachedTexture, safeLight, safeOverlay, useVBO);
            }
            // ==================== [FIX] ここまで ====================
            if (!isGuiLike) {
                mc2.gameRenderer.lightTexture().turnOffLightLayer();
            }
            poseStack.popPose();
        } finally {
            com.tacz.guns.compat.ar.ARCompat.resetAcceleration();
        }
    }



    /**

     * geo.json を読み込み、poly_mesh ボーンを PolyMeshModel に登録する。
     *
     * <h3>キューブ・メッシュ混在対応</h3>
     * cubes の消去は一切行わない。理由は次の通り:
     * <ul>
     *   <li><b>poly_mesh のみ</b>のボーンは geo.json 上で cubes が元々空。
     *       TacZ 側は何も描画しないため PolyMesh との二重描画は起きない。</li>
     *   <li><b>cubes のみ</b>のボーンは PolyMeshModel の meshMap に存在しないため
     *       PolyMesh 側は何もしない。TacZ が正常にキューブを描画する。</li>
     *   <li><b>両方を持つ混在ボーン</b>は TacZ がキューブを、PolyMesh がメッシュを
     *       それぞれ描画し、両者が正しく合わさる。cubes を消す必要はない。</li>
     * </ul>
     */

    // =========================================================================
    // PolyMesh 描画ヘルパー
    // =========================================================================

    // 【TacZ 1.2.0 対応】TacZ から渡された描画先バッファ（MultiBufferSource）を使い、
    // 書き出しは MeshyBuffers にまとめた（IrisCompat.endBatch の引数の型が変わったため）。
    private void renderPolyMeshWithStencil(PoseStack poseStack, MultiBufferSource bufferSource,
                                           ResourceLocation tex, int light, int overlay, boolean useVBO) {
        polyMeshModel.renderCutoutOnly(poseStack, bufferSource, tex, light, overlay, useVBO);
        com.example.taczmeshloader.render.MeshyBuffers.flushCutout(bufferSource, tex);
        if (polyMeshModel.hasTranslucentMeshes()) {
            polyMeshModel.renderTranslucentOnly(poseStack, bufferSource, tex, light, overlay, useVBO);
            // ステンシルが有効な間に書き出す必要があるため、ここでは後回しにせずその場で書き出す
            if (!com.tacz.guns.compat.iris.IrisCompat.endBatch(bufferSource)) {
                com.example.taczmeshloader.render.MeshyBuffers.endBatch(bufferSource, RenderType.entityTranslucentCull(tex));
            }
        }
    }

    private void renderPolyMeshNormal(PoseStack poseStack, MultiBufferSource bufferSource,
                                      ResourceLocation tex, int light, int overlay, boolean useVBO) {
        polyMeshModel.renderCutoutOnly(poseStack, bufferSource, tex, light, overlay, useVBO);
        com.example.taczmeshloader.render.MeshyBuffers.flushCutout(bufferSource, tex);
        if (polyMeshModel.hasTranslucentMeshes()) {
            polyMeshModel.renderTranslucentOnly(poseStack, bufferSource, tex, light, overlay, useVBO);
            com.example.taczmeshloader.render.MeshyBuffers.flushTranslucent(bufferSource, tex);
        }
    }

    // =========================================================================
    // 【AR 対応】Accelerated Rendering 使用時の描画（Forge 1.20.1 版からの移植）
    // =========================================================================

    /** renderWithAccelerated の実行中だけ true（renderAccelerated でメッシュを描くかの判定に使う） */
    private boolean arRenderActive = false;
    /** 今回の描画でメッシュを描き終えたか（二重描画・描き漏れ防止） */
    private boolean arMeshesDrawn = false;
    private ResourceLocation arTexture = null;
    private int arLight = 0;
    private int arOverlay = 0;

    /**
     * AR 使用時の描画。ステンシル操作・描画の確定・ライトマップの切り替えなど
     * 「その場で GL を操作する処理」は一切行わず、すべて TacZ と AR の仕組みに任せる。
     * TacZ の render は AR 使用時に {@link #renderAccelerated} を呼ぶので、TML はそれを上書きし、
     * TacZ がキューブを描き終えた直後に、同じレイヤーでメッシュを描く。
     */
    private void renderWithAccelerated(PoseStack poseStack, ItemStack stack, ItemDisplayContext transformType,
                                       RenderType renderType, int light, int overlay,
                                       float red, float green, float blue, float alpha,
                                       MultiBufferSource bufferSource) {
        arMeshesDrawn = false;
        arTexture = cachedTexture;
        arLight = light;
        arOverlay = overlay;
        arRenderActive = true;
        try {
            super.render(poseStack, stack, transformType, renderType, light, overlay, red, green, blue, alpha, bufferSource);
        } finally {
            arRenderActive = false;
        }
        if (!arMeshesDrawn) {
            // 念のため: TacZ が AR 用の経路を通らなかった場合は、今のレイヤーのまま描く
            drawMeshesForAccelerated(poseStack, bufferSource);
        }
    }

    /**
     * TacZ 本体の AR 用描画（BedrockGunModel#renderAccelerated）を上書き。
     *
     * <p>【スコープのレンズに銃が映り込む修正】TacZ は「レンズ部分には銃本体を描かない」ステンシル処理を、
     * レイヤー -940 の直前・直後の処理として登録する。しかし AR はこの処理を「そのレイヤーで実際に
     * 何かを描いたとき」にしか受け取らないため、キューブが 1 つも無い（全部メッシュの）銃では
     * TacZ の処理が一度も登録されない。そこで TacZ と同じ処理を TML 自身も登録する。</p>
     */
    @Override
    public void renderAccelerated(PoseStack matrixStack, ItemStack gunItem, ItemDisplayContext transformType,
                                  RenderType renderType, int light, int overlay, MultiBufferSource bufferSource) {
        super.renderAccelerated(matrixStack, gunItem, transformType, renderType, light, overlay, bufferSource);
        if (!arRenderActive || arMeshesDrawn) return;

        final boolean useScopeStencil = currentScopeUsesStencil();
        com.tacz.guns.compat.ar.ARCompat.setRenderLayer(-943 + 3);
        com.tacz.guns.compat.ar.ARCompat.setRenderBeforeFunction(() -> {
            if (useScopeStencil) {
                com.tacz.guns.util.RenderHelper.enableItemEntityStencilTest();
                com.mojang.blaze3d.systems.RenderSystem.stencilFunc(org.lwjgl.opengl.GL11.GL_GREATER, 127, 0xFF);
            }
            com.mojang.blaze3d.systems.RenderSystem.stencilOp(
                    org.lwjgl.opengl.GL11.GL_KEEP, org.lwjgl.opengl.GL11.GL_KEEP, org.lwjgl.opengl.GL11.GL_KEEP);
        });
        com.tacz.guns.compat.ar.ARCompat.setRenderAfterFunction(() -> {
            com.tacz.guns.util.RenderHelper.disableItemEntityStencilTest();
            com.mojang.blaze3d.systems.RenderSystem.clearStencil(0);
            com.mojang.blaze3d.systems.RenderSystem.clear(org.lwjgl.opengl.GL11.GL_STENCIL_BUFFER_BIT, Minecraft.ON_OSX);
        });
        try {
            drawMeshesForAccelerated(matrixStack, bufferSource);
        } finally {
            com.tacz.guns.compat.ar.ARCompat.resetRenderAfterFunction();
            com.tacz.guns.compat.ar.ARCompat.resetRenderBeforeFunction();
            com.tacz.guns.compat.ar.ARCompat.resetRenderLayer();
        }
    }

    /**
     * 今付いているスコープが、銃本体にステンシル処理を必要とするか（TacZ の renderAccelerated と同じ判定）。
     * TacZ の render の中で呼ぶこと（付いているアタッチメントの情報は render の中で更新されるため）。
     */
    private boolean currentScopeUsesStencil() {
        ItemStack scopeItem = getCurrentAttachmentItem().get(com.tacz.guns.api.item.attachment.AttachmentType.SCOPE);
        if (scopePosPath == null || scopeItem == null || scopeItem.isEmpty()) return false;
        com.tacz.guns.api.item.IAttachment iAttachment = com.tacz.guns.api.item.IAttachment.getIAttachmentOrNull(scopeItem);
        if (iAttachment == null) return false;
        return TimelessAPI.getClientAttachmentIndex(iAttachment.getAttachmentId(scopeItem))
                .map(com.tacz.guns.client.resource.index.ClientAttachmentIndex::isScope)
                .orElse(false);
    }

    /** メッシュを描く（VBO は使わず通常描画 → PolyMesh#renderAccelerated で AR に載る）。 */
    private void drawMeshesForAccelerated(PoseStack poseStack, MultiBufferSource bufferSource) {
        arMeshesDrawn = true;
        if (arTexture == null) return;
        // Fabric 版の元の設計と同じく、シェーダーの影の描画ではメッシュを描かない（影はキューブ部分で十分）
        if (com.tacz.guns.compat.iris.IrisCompat.isRenderShadow()) return;
        polyMeshModel.renderCutoutOnly(poseStack, bufferSource, arTexture, arLight, arOverlay, false);
        if (polyMeshModel.hasTranslucentMeshes()) {
            polyMeshModel.renderTranslucentOnly(poseStack, bufferSource, arTexture, arLight, arOverlay, false);
        }
    }

    public void loadPolyMesh(ResourceLocation modelLocation) {
        try {
            if (this.polyMeshModel != null) {
                this.polyMeshModel.close();
            }

            var resource = Minecraft.getInstance().getResourceManager()
                    .getResource(modelLocation).orElseThrow();

            try (var reader = new InputStreamReader(resource.open())) {
                JsonObject rawJson = JsonParser.parseReader(reader).getAsJsonObject();

                IPolyMeshBone adaptedRoot = new IPolyMeshBone() {
                    @Override public String getName()    { return "meshy_dummy_root"; }
                    @Override public float getPivotX()   { return 0; }
                    @Override public float getPivotY()   { return 0; }
                    @Override public float getPivotZ()   { return 0; }
                    @Override public float getRotX()     { return 0; }
                    @Override public float getRotY()     { return 0; }
                    @Override public float getRotZ()     { return 0; }
                    @Override public boolean isVisible() { return true; }
                    @Override public void applyTransform(PoseStack ps) {}
                    @Override
                    public List<? extends IPolyMeshBone> getChildren() {
                        if (cachedRootChildren != null) return cachedRootChildren;
                        cachedRootChildren = getShouldRender().stream()
                                .map(TaczPartAdapter::new).collect(Collectors.toList());
                        return cachedRootChildren;
                    }
                };

                this.polyMeshModel = new PolyMeshModel(adaptedRoot, rawJson);

                // cubes の消去は一切行わない（クラス Javadoc 参照）

                this.cachedTexture = null;
                this.cachedRootChildren = null;

                com.example.taczmeshloader.render.ShaderStateTracker.registerModel(this.polyMeshModel);
                cachedHasMagMesh = this.polyMeshModel.hasMeshInSubtree(GunModelConstant.MAG_NORMAL_NODE);
                cachedHasAdditionalMagMesh = this.polyMeshModel.hasMeshInSubtree(GunModelConstant.MAG_ADDITIONAL_NODE);

                // loadPolyMesh 後に additional_magazine の FunctionalRenderer を再セットアップする。
                // BedrockGunModel のコンストラクタで setFunctionalRenderer が呼ばれた時点では
                // cachedHasMagMesh / cachedHasAdditionalMagMesh がまだ false のため、
                // PolyMesh 描画のフックが適用されていない。
                // poly_mesh が確定した今のタイミングで改めてフックを適用する。
                if (cachedHasMagMesh || cachedHasAdditionalMagMesh) {
                    applyAdditionalMagazineMeshHook();
                }

                MESH_LOG.info("[MeshyLoader] Loaded poly_mesh from: {}", modelLocation);
            }
        } catch (Exception e) {
            MESH_LOG.error("[MeshyDebug][loadPolyMesh] FAILED: location={}", modelLocation, e);
        }
    }

    /**
     * additional_magazine ボーンの FunctionalRenderer に poly_mesh 描画フックを適用する。
     *
     * <p>このメソッドは loadPolyMesh() の末尾から呼ばれる。
     * BedrockGunModel のコンストラクタで設定された FunctionalRenderer の上に、
     * PolyMesh の magazine サブツリー描画を追加でラップする。</p>
     *
     * <h3>描画戦略</h3>
     * <ul>
     *   <li>TacZ オリジナルの FunctionalRenderer（キューブ描画 + visible 制御）を先に実行</li>
     *   <li>additional_magazine の visible が true のとき（アニメーション中）のみ、
     *       続けて poly_mesh の magazine サブツリーを同じ VertexConsumer に書き込む</li>
     *   <li>additional_magazine サブツリー自体に poly_mesh がある場合はそちらも描画</li>
     * </ul>
     */
    private void applyAdditionalMagazineMeshHook() {
        com.tacz.guns.client.model.bedrock.ModelRendererWrapper wrapper =
                modelMap.get(GunModelConstant.MAG_ADDITIONAL_NODE);
        if (wrapper == null) return;

        com.tacz.guns.client.model.bedrock.BedrockPart part = wrapper.getModelRenderer();
        if (!(part instanceof com.tacz.guns.client.model.FunctionalBedrockPart functionalPart)) return;

        // 現在セットされている FunctionalRenderer を取得しておく
        // （BedrockGunModel のコンストラクタが設定した renderAdditionalMagazine ラムダ）
        java.util.function.Function<com.tacz.guns.client.model.bedrock.BedrockPart,
                IFunctionalRenderer> existingFunction = functionalPart.functionalRenderer;

        functionalPart.functionalRenderer = (bp) -> {
            // 既存のレンダラー（TacZ オリジナル: キューブ描画）を取得
            IFunctionalRenderer originalRenderer = (existingFunction != null) ? existingFunction.apply(bp) : null;

            // 【TacZ 1.2.0 対応】IFunctionalRenderer に描画先バッファ付きの render が追加されたため、
            // 両方の版を実装し、バッファ付きで呼ばれた場合は TacZ オリジナルにもそのまま渡す。
            return new IFunctionalRenderer() {
                @Override
                public void render(PoseStack poseStack, com.mojang.blaze3d.vertex.VertexConsumer vertexBuffer,
                                   ItemDisplayContext transformType, int light, int overlay) {
                    if (originalRenderer != null) {
                        originalRenderer.render(poseStack, vertexBuffer, transformType, light, overlay);
                    }
                    renderMagazineMesh(bp, poseStack, vertexBuffer, light, overlay);
                }

                @Override
                public void render(PoseStack poseStack, com.mojang.blaze3d.vertex.VertexConsumer vertexBuffer,
                                   ItemDisplayContext transformType, int light, int overlay,
                                   MultiBufferSource bufferSource) {
                    if (originalRenderer != null) {
                        originalRenderer.render(poseStack, vertexBuffer, transformType, light, overlay, bufferSource);
                    }
                    renderMagazineMesh(bp, poseStack, vertexBuffer, light, overlay);
                }
            };
        };
    }

    /** additional_magazine 用の poly_mesh 描画（旧ラムダ内の処理をそのまま移動）。 */
    private void renderMagazineMesh(com.tacz.guns.client.model.bedrock.BedrockPart bp, PoseStack poseStack,
                                    com.mojang.blaze3d.vertex.VertexConsumer vertexBuffer, int light, int overlay) {

        // 2. additional_magazine の visible が true のときのみ poly_mesh を描画する。
        //    visible は ModelAdditionalMagazineListener によってアニメーション再生中に
        //    true にセットされる。false のときは描画しない（TacZ と同じ挙動）。
        if (!bp.visible) return;

        if (hasPolyMesh()) {
            // 2a. magazine（MAG_NORMAL_NODE）サブツリーの poly_mesh を描画。
            //     TacZ オリジナルが magazine キューブを複製して描画するのと同様に、
            //     PolyMesh 側も magazine メッシュを additional_magazine の座標に描画する。
            if (cachedHasMagMesh) {
                polyMeshModel.renderSubtreeDirect(
                        GunModelConstant.MAG_NORMAL_NODE, poseStack, vertexBuffer, light, overlay);
            }
            // 2b. additional_magazine サブツリー自体の poly_mesh を描画。
            if (cachedHasAdditionalMagMesh) {
                polyMeshModel.renderSubtreeDirect(
                        GunModelConstant.MAG_ADDITIONAL_NODE, poseStack, vertexBuffer, light, overlay);
            }
        }
    }

    /**
     * BedrockGunModel のコンストラクタが MAG_ADDITIONAL_NODE に対して
     * setFunctionalRenderer を呼んだタイミングでは、まだ loadPolyMesh() が
     * 実行されていないため cachedHasMagMesh が false になっている。
     * そのため、ここでは super を呼ぶだけにとどめ、実際のフック適用は
     * loadPolyMesh() 末尾の applyAdditionalMagazineMeshHook() に委ねる。
     */
    @Override
    public void setFunctionalRenderer(String node,
                                      java.util.function.Function<com.tacz.guns.client.model.bedrock.BedrockPart,
                                              IFunctionalRenderer> function) {
        super.setFunctionalRenderer(node, function);
        // loadPolyMesh() 後に再度呼ばれた場合（外部から上書き）は何もしない。
        // フック適用は loadPolyMesh() → applyAdditionalMagazineMeshHook() が担う。
    }

    /**
     * アニメーション用リスナーのサプライ。
     * BedrockGunModel の実装を継承しつつ、additional_magazine ノードに対して
     * {@link MeshAdditionalMagazineListener} を返すことで、
     * poly_mesh モデルの additional_magazine サブツリーの visible も
     * 同時に制御する。
     */
    @Override
    public AnimationListener supplyListeners(String nodeName, ObjectAnimationChannel.ChannelType type) {
        AnimationListener listener = super.supplyListeners(nodeName, type);
        if (listener == null) return null;

        if (GunModelConstant.MAG_ADDITIONAL_NODE.equals(nodeName) && hasPolyMesh()
                && (cachedHasMagMesh || cachedHasAdditionalMagMesh)) {
            // BedrockGunModel.supplyListeners は MAG_ADDITIONAL_NODE に対して
            // すでに ModelAdditionalMagazineListener を返している（BedrockPart.visible を true にする）。
            // ここではさらにそれをラップして、PolyMeshModel 側の除外制御も連動させる。
            return new MeshAdditionalMagazineListener(listener, this);
        }
        return listener;
    }

    /**
     * アニメーションリセット時に additional_magazine poly_mesh の除外設定も
     * cleanAnimationTransform に合わせてリセットする。
     */
    @Override
    public void cleanAnimationTransform() {
        super.cleanAnimationTransform();
        // super.cleanAnimationTransform() が additionalMagazineNode.visible = false にする。
        // PolyMeshModel 側の除外設定は render() の冒頭で毎フレーム再設定するため、
        // ここで明示的にリセットする必要はない。
    }

    /**
     * 【TacZ 1.2.0 新スコープレンズ対応】TML がステンシル作り直しのためにスコープを
     * 描き直している最中なら true（描画スレッドからのみ使う）。
     */
    private static boolean reRenderingScope = false;

    public static boolean isReRenderingScope() { return reRenderingScope; }

    public boolean hasPolyMesh() { return polyMeshModel != null; }

    /**
     * 【TacZ 1.2.0 対応】読み込んだファイルに実際にメッシュが含まれていれば true。
     * hasPolyMesh() は「メッシュ読み込み処理が動いたか」しか見ておらず、
     * キューブだけのモデルでも true になるため、こちらで中身まで確認する。
     */
    public boolean hasMeshData() { return polyMeshModel != null && polyMeshModel.hasAnyMesh(); }

    /** LODモデル用テクスチャを固定する。checkLod介入時に呼ぶ。 */
    public void setOverrideTexture(ResourceLocation texture) {
        this.overrideTexture = texture;
        this.cachedTexture = null;
    }

    public static void register() {
        com.tacz.guns.api.client.other.GunModelTypeManager.registerModelType(
                "mesh", TaczPolyMeshGunModel::new);
        MESH_LOG.info("[TacZMeshLoader] Registered TacZ model type: meshy");
    }

    // =========================================================================
    // 内部クラス
    // =========================================================================

    /**
     * additional_magazine アニメーションリスナーの PolyMesh 対応版。
     *
     * <p>BedrockGunModel の {@link ModelAdditionalMagazineListener} は
     * {@code BedrockPart.visible = true} にするだけだが、このリスナーは
     * {@link PolyMeshModel#clearExcludeSubtree()} を追加で呼ぶことで、
     * render() 冒頭で設定した除外を解除し、FunctionalRenderer 経由での
     * poly_mesh 描画が正しく動くようにする。</p>
     *
     * <p>実際の poly_mesh 描画は {@link #applyAdditionalMagazineMeshHook()} が
     * セットした FunctionalRenderer 内で行うため、ここでは除外制御のみ担当する。</p>
     */
    private static class MeshAdditionalMagazineListener implements AnimationListener {
        private final AnimationListener delegate;
        private final TaczPolyMeshGunModel model;

        MeshAdditionalMagazineListener(AnimationListener delegate, TaczPolyMeshGunModel model) {
            this.delegate = delegate;
            this.model = model;
        }

        @Override
        public void update(float[] values, boolean blend) {
            delegate.update(values, blend);
            // additional_magazine アニメーション再生中は polyMeshModel の
            // additional_magazine サブツリー除外を解除する。
            // これにより FunctionalRenderer 内の renderSubtreeDirect が機能する。
            if (model.polyMeshModel != null) {
                model.polyMeshModel.clearExcludeSubtree();
            }
        }

        @Override
        public float[] initialValue() { return delegate.initialValue(); }

        @Override
        public ObjectAnimationChannel.ChannelType getType() { return delegate.getType(); }
    }

    /**
     * BedrockPart（TacZ ボーン）を {@link IPolyMeshBone} に適合させるアダプタ。
     */
    private static class TaczPartAdapter implements IPolyMeshBone {
        private final BedrockPart part;
        private List<IPolyMeshBone> cachedChildren;
        TaczPartAdapter(BedrockPart part) { this.part = part; }
        @Override public String getName()        { return part.name == null ? "" : part.name; }
        @Override public float getPivotX()       { return part.x; }
        @Override public float getPivotY()       { return part.y; }
        @Override public float getPivotZ()       { return part.z; }
        @Override public float getRotX()         { return part.xRot; }
        @Override public float getRotY()         { return part.yRot; }
        @Override public float getRotZ()         { return part.zRot; }
        @Override public float getScaleX()       { return part.xScale == 0 ? 1f : part.xScale; }
        @Override public float getScaleY()       { return part.yScale == 0 ? 1f : part.yScale; }
        @Override public float getScaleZ()       { return part.zScale == 0 ? 1f : part.zScale; }
        @Override public boolean isVisible()     { return part.visible; }
        @Override public boolean isIlluminated() { return part.illuminated; }
        @Override
        public List<? extends IPolyMeshBone> getChildren() {
            if (cachedChildren != null) return cachedChildren;
            cachedChildren = new ArrayList<>();
            if (part.children != null) {
                for (BedrockPart c : part.children) cachedChildren.add(new TaczPartAdapter(c));
            }
            return cachedChildren;
        }
        @Override public void applyTransform(PoseStack ps) { part.translateAndRotateAndScale(ps); }
    }
}