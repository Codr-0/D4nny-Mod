package com.codr.danny;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.layers.ItemInHandLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;

public class Ryl3yRenderer extends HumanoidMobRenderer<Ryl3yEntity, PlayerModel<Ryl3yEntity>> {

    private static final ResourceLocation SKIN =
            ResourceLocation.fromNamespaceAndPath(D4nny.MODID, "textures/entity/skinforryl3y.png");

    public Ryl3yRenderer(EntityRendererProvider.Context context) {
        super(context, new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER), false), 0.5F);
        this.addLayer(new HumanoidArmorLayer<>(
                this,
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_INNER_ARMOR)),
                new HumanoidModel<>(context.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)),
                context.getModelManager()
        ));
    }

    @Override
    public ResourceLocation getTextureLocation(Ryl3yEntity entity) {
        return SKIN;
    }

    @Override
    protected boolean shouldShowName(Ryl3yEntity entity) {
        return !entity.isClone() && super.shouldShowName(entity);
    }

    @Override
    public void render(Ryl3yEntity entity, float entityYaw, float partialTicks,
                       PoseStack poseStack, MultiBufferSource buffer, int packedLight) {
        this.updateArmPoses(entity);

        if (!entity.isClone()) {
            this.shadowRadius = 0.5F;
            super.render(entity, entityYaw, partialTicks, poseStack, buffer, packedLight);
            return;
        }

        // Ghostly white translucent clone pass (shadowless, glowing pale mist)
        this.shadowRadius = 0.0F;
        poseStack.pushPose();

        this.model.attackTime = this.getAttackAnim(entity, partialTicks);
        this.model.riding = entity.isPassenger();
        this.model.young = entity.isBaby();

        float bodyRot = Mth.rotLerp(partialTicks, entity.yBodyRotO, entity.yBodyRot);
        float headRot = Mth.rotLerp(partialTicks, entity.yHeadRotO, entity.yHeadRot);
        float netHeadYaw = headRot - bodyRot;
        float headPitch = Mth.lerp(partialTicks, entity.xRotO, entity.getXRot());
        float scale = entity.getScale();
        float bob = this.getBob(entity, partialTicks);

        poseStack.scale(scale, scale, scale);
        this.setupRotations(entity, poseStack, bob, bodyRot, partialTicks, scale);
        poseStack.scale(-1.0F, -1.0F, 1.0F);
        this.scale(entity, poseStack, partialTicks);
        poseStack.translate(0.0F, -1.501F, 0.0F);

        float walkSpeed = 0.0F;
        float walkPos = 0.0F;
        if (!entity.isPassenger() && entity.isAlive()) {
            walkSpeed = Math.min(entity.walkAnimation.speed(partialTicks), 1.0F);
            walkPos = entity.walkAnimation.position(partialTicks);
        }

        this.model.prepareMobModel(entity, walkPos, walkSpeed, partialTicks);
        this.model.setupAnim(entity, walkPos, walkSpeed, bob, netHeadYaw, headPitch);

        int whiteOverlay = OverlayTexture.pack(OverlayTexture.u(1.0F), OverlayTexture.v(false));
        RenderType ghostType = RenderType.entityTranslucentEmissive(this.getTextureLocation(entity));
        VertexConsumer vc = buffer.getBuffer(ghostType);
        this.model.renderToBuffer(poseStack, vc, LightTexture.FULL_BRIGHT, whiteOverlay, 0xA6FFFFFF);

        // Keep the clone's bow visible in its hands while drawing
        for (RenderLayer<Ryl3yEntity, PlayerModel<Ryl3yEntity>> layer : this.layers) {
            if (layer instanceof ItemInHandLayer<?, ?>) {
                layer.render(poseStack, buffer, LightTexture.FULL_BRIGHT, entity,
                        walkPos, walkSpeed, partialTicks, bob, netHeadYaw, headPitch);
            }
        }

        poseStack.popPose();
    }

    private void updateArmPoses(Ryl3yEntity entity) {
        PlayerModel<Ryl3yEntity> model = this.getModel();
        HumanoidModel.ArmPose mainPose = getArmPose(entity, InteractionHand.MAIN_HAND);
        HumanoidModel.ArmPose offPose = getArmPose(entity, InteractionHand.OFF_HAND);
        if (mainPose.isTwoHanded()) {
            offPose = entity.getOffhandItem().isEmpty()
                    ? HumanoidModel.ArmPose.EMPTY
                    : HumanoidModel.ArmPose.ITEM;
        }
        if (entity.getMainArm() == HumanoidArm.RIGHT) {
            model.rightArmPose = mainPose;
            model.leftArmPose = offPose;
        } else {
            model.rightArmPose = offPose;
            model.leftArmPose = mainPose;
        }
    }

    private static HumanoidModel.ArmPose getArmPose(Ryl3yEntity entity, InteractionHand hand) {
        ItemStack stack = entity.getItemInHand(hand);
        if (stack.isEmpty()) return HumanoidModel.ArmPose.EMPTY;
        if (entity.isUsingItem() && entity.getUsedItemHand() == hand && stack.getItem() instanceof BowItem) {
            return HumanoidModel.ArmPose.BOW_AND_ARROW;
        }
        return HumanoidModel.ArmPose.ITEM;
    }
}