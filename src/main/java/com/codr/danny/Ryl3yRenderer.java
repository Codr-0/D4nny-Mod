package com.codr.danny;

import net.minecraft.client.model.HumanoidArmorModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.resources.ResourceLocation;

public class Ryl3yRenderer extends HumanoidMobRenderer<Ryl3yEntity, PlayerModel<Ryl3yEntity>> {

    // Flip to true if skinforryley.png uses 3px slim/Alex arms
    private static final boolean SLIM = false;
    private static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "textures/entity/skinforryley.png");

    public Ryl3yRenderer(EntityRendererProvider.Context context) {
        super(
                context,
                new PlayerModel<>(
                        context.bakeLayer(SLIM ? ModelLayers.PLAYER_SLIM : ModelLayers.PLAYER),
                        SLIM
                ),
                0.5F
        );
        this.addLayer(new HumanoidArmorLayer<>(
                this,
                new HumanoidArmorModel<>(context.bakeLayer(
                        SLIM ? ModelLayers.PLAYER_SLIM_INNER_ARMOR : ModelLayers.PLAYER_INNER_ARMOR
                )),
                new HumanoidArmorModel<>(context.bakeLayer(
                        SLIM ? ModelLayers.PLAYER_SLIM_OUTER_ARMOR : ModelLayers.PLAYER_OUTER_ARMOR
                )),
                context.getModelManager()
        ));
    }

    @Override
    public ResourceLocation getTextureLocation(Ryl3yEntity entity) {
        return TEXTURE;
    }
}