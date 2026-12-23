package com.codr.danny;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.resources.ResourceLocation;

public class N0ahRenderer extends HumanoidMobRenderer<N0ahEntity, PlayerModel<N0ahEntity>> {

    private static final ResourceLocation SKIN =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "textures/entity/skinfornoah.png");

    public N0ahRenderer(EntityRendererProvider.Context context) {
        // Matches FakePlayerTabSkins (Model.WIDE); switch to PLAYER_SLIM + true if skin uses 3px arms
        super(context, new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER), false), 0.5F);
        this.addLayer(new HumanoidArmorLayer<>(
                this,
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_INNER_ARMOR)),
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)),
                context.getModelManager()
        ));
    }

    @Override
    public ResourceLocation getTextureLocation(N0ahEntity entity) {
        return SKIN;
    }
}