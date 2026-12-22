package com.codr.danny;

import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.resources.ResourceLocation;

public class D4nnyRenderer extends HumanoidMobRenderer<D4nnyEntity, PlayerModel<D4nnyEntity>> {

    private static final ResourceLocation SKIN =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "textures/entity/skinfordanny.png");

    public D4nnyRenderer(EntityRendererProvider.Context context) {
        // Change to ModelLayers.PLAYER_SLIM and true if the skin uses 3px slim arms
        super(context, new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER), false), 0.5F);
        this.addLayer(new HumanoidArmorLayer<>(
                this,
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_INNER_ARMOR)),
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)),
                context.getModelManager()
        ));
    }

    @Override
    public ResourceLocation getTextureLocation(D4nnyEntity entity) {
        return SKIN;
    }
}
