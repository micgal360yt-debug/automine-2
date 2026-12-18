package com.example.automine;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;

import java.util.List;

public class AutoMineClient implements ClientModInitializer {
    // ===== USTAWIENIA (20 ticków = 1 sekunda) =====
    private static final int PICKUP_WAIT = 10;        // czas na podniesienie obsydianu po wykopaniu
    private static final int GUI_WAIT    = 20 * 3;    // ile czekac na menu po /home
    private static final int TP_WAIT     = 20 * 5;    // czekanie na teleport po /home
    private static final int WALK_TICKS  = 20 * 2;    // jak dlugo isc do przodu do portalu
    private static final int PORTAL_WAIT = 20 * 8;    // czekanie w portalu na przeniesienie
    private static final int EAT_INTERVAL = 20 * 60 * 3; // jedzenie co 3 minuty

    private static final List<Item> MEAT = List.of(
        Items.COOKED_BEEF, Items.COOKED_PORKCHOP, Items.COOKED_MUTTON,
        Items.COOKED_CHICKEN, Items.COOKED_RABBIT, Items.COOKED_COD, Items.COOKED_SALMON,
        Items.BEEF, Items.PORKCHOP, Items.MUTTON, Items.CHICKEN, Items.RABBIT, Items.ROTTEN_FLESH);

    private enum State { MINING, PICKUP, WAIT_GUI, WAIT_HOME, TURN, DROP, TURN_BACK, WALK, WAIT_PORTAL, EAT }

    private static KeyBinding toggleKey;
    private boolean enabled = false;
    private State state = State.MINING;
    private int eatTicks = 0, stateTicks = 0, prevSlot = 0;
    private float origYaw;
    private BlockPos target = null; // obsydian, w ktory teraz patrzymy

    @Override
    public void onInitializeClient() {
        KeyBinding.Category category = KeyBinding.Category.create(Identifier.of("automine", "main"));
        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
            "key.automine.toggle", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_R, category));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(MinecraftClient c) {
        while (toggleKey.wasPressed()) {
            enabled = !enabled;
            state = State.MINING; eatTicks = 0; stateTicks = 0; target = null;
            c.options.attackKey.setPressed(false);
            c.options.useKey.setPressed(false);
            c.options.forwardKey.setPressed(false);
            if (c.player != null)
                c.player.sendMessage(Text.literal("AutoMine: " + (enabled ? "ON" : "OFF")), true);
        }
        ClientPlayerEntity p = c.player;
        if (!enabled || p == null || c.world == null || c.interactionManager == null) return;

        switch (state) {
            case MINING -> {
                c.options.attackKey.setPressed(true);
                eatTicks++;

                // czy obsydian, w ktory patrzylismy, wlasnie zniknal (wykopany)?
                if (target != null && c.world.getBlockState(target).isAir()) {
                    target = null;
                    c.options.attackKey.setPressed(false);
                    stateTicks = 0; state = State.PICKUP;
                    return;
                }
                // zapamietaj obsydian na celowniku
                if (c.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                        && c.world.getBlockState(hit.getBlockPos()).isOf(Blocks.OBSIDIAN)) {
                    target = hit.getBlockPos();
                }

                if (eatTicks >= EAT_INTERVAL) {
                    int slot = findFoodSlot(p);
                    if (slot < 0) { eatTicks = 0; p.sendMessage(Text.literal("AutoMine: brak mieska w hotbarze!"), true); return; }
                    c.options.attackKey.setPressed(false);
                    prevSlot = p.getInventory().getSelectedSlot();
                    p.getInventory().setSelectedSlot(slot);
                    c.options.useKey.setPressed(true);
                    stateTicks = 0; state = State.EAT;
                }
            }
            case PICKUP -> {
                if (++stateTicks >= PICKUP_WAIT) {
                    p.networkHandler.sendChatCommand("home"); // odrazu po wykopaniu
                    stateTicks = 0; state = State.WAIT_GUI;
                }
            }
            case WAIT_GUI -> {
                // jesli po /home otworzylo sie menu, kliknij ikone obsydianu
                if (p.currentScreenHandler != p.playerScreenHandler) {
                    for (var slot : p.currentScreenHandler.slots) {
                        if (slot.inventory != p.getInventory() && slot.getStack().isOf(Items.OBSIDIAN)) {
                            c.interactionManager.clickSlot(p.currentScreenHandler.syncId, slot.id, 0, SlotActionType.PICKUP, p);
                            stateTicks = 0; state = State.WAIT_HOME;
                            return;
                        }
                    }
                }
                if (++stateTicks >= GUI_WAIT) {
                    if (p.currentScreenHandler != p.playerScreenHandler) p.closeHandledScreen();
                    stateTicks = 0; state = State.WAIT_HOME; // brak menu - zakladamy, ze /home teleportuje od razu
                }
            }
            case WAIT_HOME -> {
                if (++stateTicks >= TP_WAIT) {
                    origYaw = p.getYaw();
                    p.setYaw(origYaw + 180f); // obrot do tylu
                    stateTicks = 0; state = State.TURN;
                }
            }
            case TURN -> {
                if (++stateTicks >= 5) { stateTicks = 0; state = State.DROP; }
            }
            case DROP -> {
                if (++stateTicks % 2 == 0) {
                    int slot = findObsidianSlot(p);
                    if (slot < 0) { state = State.TURN_BACK; return; }
                    c.interactionManager.clickSlot(p.playerScreenHandler.syncId, slot, 1, SlotActionType.THROW, p);
                }
            }
            case TURN_BACK -> {
                p.setYaw(origYaw);
                c.options.forwardKey.setPressed(true); // idziemy do portalu
                stateTicks = 0; state = State.WALK;
            }
            case WALK -> {
                if (++stateTicks >= WALK_TICKS) {
                    c.options.forwardKey.setPressed(false);
                    stateTicks = 0; state = State.WAIT_PORTAL;
                }
            }
            case WAIT_PORTAL -> {
                if (++stateTicks >= PORTAL_WAIT) { target = null; state = State.MINING; }
            }
            case EAT -> {
                if (++stateTicks >= 40) {
                    c.options.useKey.setPressed(false);
                    p.getInventory().setSelectedSlot(prevSlot);
                    eatTicks = 0; state = State.MINING;
                }
            }
        }
    }

    // slot w playerScreenHandler: 9-35 ekwipunek, 36-44 hotbar
    private int findObsidianSlot(ClientPlayerEntity p) {
        for (int i = 9; i <= 44; i++)
            if (p.playerScreenHandler.getSlot(i).getStack().isOf(Items.OBSIDIAN)) return i;
        return -1;
    }

    private int findFoodSlot(ClientPlayerEntity p) {
        for (Item meat : MEAT)
            for (int h = 0; h < 9; h++)
                if (p.getInventory().getStack(h).isOf(meat)) return h;
        return -1;
    }
}
