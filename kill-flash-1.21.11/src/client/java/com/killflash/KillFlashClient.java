package com.killflash;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;

import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

public class KillFlashClient implements ClientModInitializer {
    public static final String MOD_ID = "killflash";
    private static KillFlashConfig config;

    private static volatile long flashStartNanos = 0L;
    private static volatile long lastTriggerMs = 0L;

    private static final long TRIGGER_COOLDOWN_MS = 450L;
    private static final long TRACK_ATTACK_MS = 4000L;

    // Tracks recently attacked entities (UUID -> timestamp in ms)
    private static final Map<UUID, Long> recentlyAttacked = new ConcurrentHashMap<>();

    @Override
    public void onInitializeClient() {
        config = KillFlashConfig.load();

        // 1. Render fullscreen flash overlay on top of all HUD elements
        HudElementRegistry.addLast(Identifier.of(MOD_ID, "flash_overlay"), this::renderFlash);

        // 2. Track entities we attack for singleplayer / direct death detection
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (world.isClient() && entity instanceof LivingEntity) {
                if (!config.playersOnly || entity instanceof PlayerEntity) {
                    recentlyAttacked.put(entity.getUuid(), System.currentTimeMillis());
                }
            }
            return ActionResult.PASS;
        });

        // 3. Check recently attacked entities on each client tick
        ClientTickEvents.END_CLIENT_TICK.register(this::onClientTick);

        // 4. Detect kill messages in server chat (e.g. "_Crusified was slain by quenox | LT3")
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay) {
                checkKillMessage(message.getString());
            }
        });
        ClientReceiveMessageEvents.CHAT.register((message, signedMessage, sender, params, receptionTimestamp) -> {
            checkKillMessage(message.getString());
        });

        // 5. Client commands: /killflash test | opacity | duration | color | playersOnly | toggle
        registerCommands();
    }

    private void renderFlash(DrawContext context, RenderTickCounter tickCounter) {
        if (!config.enabled || flashStartNanos == 0L) {
            return;
        }

        double elapsedMs = (System.nanoTime() - flashStartNanos) / 1_000_000.0;
        double duration = config.durationMs;

        if (elapsedMs < 0 || elapsedMs >= duration) {
            flashStartNanos = 0L;
            return;
        }

        float progress = (float) (elapsedMs / duration);
        // Quadratic ease-out: instant bright peak, smooth fade out
        float ease = (1.0f - progress) * (1.0f - progress);
        float maxAlpha = config.maxOpacityPercent / 100.0f;
        int alpha = Math.min(255, Math.max(0, Math.round(maxAlpha * ease * 255.0f)));

        if (alpha <= 0) {
            return;
        }

        int color = (alpha << 24) | config.getRgbInt();
        context.fill(0, 0, context.getScaledWindowWidth(), context.getScaledWindowHeight(), color);
    }

    private void onClientTick(MinecraftClient client) {
        if (!config.enabled || client.world == null || client.player == null) {
            recentlyAttacked.clear();
            return;
        }

        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, Long>> it = recentlyAttacked.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Long> entry = it.next();
            if (now - entry.getValue() > TRACK_ATTACK_MS) {
                it.remove();
                continue;
            }

            Entity target = client.world.getEntity(entry.getKey());
            if (target instanceof LivingEntity living && (living.isDead() || living.getHealth() <= 0.0f)) {
                it.remove();
                triggerFlash();
            }
        }
    }

    private void checkKillMessage(String rawText) {
        if (!config.enabled || rawText == null || rawText.isEmpty()) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) {
            return;
        }

        String playerName = client.player.getName().getString();
        if (playerName == null || playerName.isEmpty()) {
            return;
        }

        // Strip Minecraft formatting codes (§x) if any remain
        String text = rawText.replaceAll("§[0-9a-fk-orA-FK-OR]", "");

        // Ignore if our own name is at the very beginning (we died, not killed)
        if (text.startsWith(playerName + " ")) {
            return;
        }

        String escapedName = Pattern.quote(playerName);
        String lower = text.toLowerCase(Locale.ROOT);

        // Common vanilla & PvP server kill patterns:
        // "<victim> was slain by <you>", "<victim> was shot by <you>", "<victim> killed by <you>",
        // "убит игроком <you>", etc.
        boolean hasKillVerb = lower.contains("was slain by")
                || lower.contains("was killed by")
                || lower.contains("was shot by")
                || lower.contains("was blown up by")
                || lower.contains("was knocked into")
                || lower.contains("was doomed to fall by")
                || lower.contains("was burnt to a crisp whilst fighting")
                || lower.contains("tried to swim in lava to escape")
                || lower.contains("whilst fighting")
                || lower.contains("killed")
                || lower.contains("slain")
                || lower.contains("убит")
                || lower.contains("убил");

        if (hasKillVerb && Pattern.compile("\\b" + escapedName + "\\b").matcher(text).find()) {
            triggerFlash();
        }
    }

    public static void triggerFlash() {
        long now = System.currentTimeMillis();
        if (now - lastTriggerMs < TRIGGER_COOLDOWN_MS) {
            return;
        }
        lastTriggerMs = now;
        flashStartNanos = System.nanoTime();
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(ClientCommandManager.literal("killflash")
                .then(ClientCommandManager.literal("test")
                    .executes(ctx -> {
                        lastTriggerMs = 0L;
                        triggerFlash();
                        return 1;
                    }))
                .then(ClientCommandManager.literal("toggle")
                    .executes(ctx -> {
                        config.enabled = !config.enabled;
                        config.save();
                        ctx.getSource().sendFeedback(Text.literal(
                                "§a[KillFlash] " + (config.enabled ? "Включено" : "Выключено")));
                        return 1;
                    }))
                .then(ClientCommandManager.literal("opacity")
                    .then(ClientCommandManager.argument("percent", IntegerArgumentType.integer(5, 100))
                        .executes(ctx -> {
                            config.maxOpacityPercent = IntegerArgumentType.getInteger(ctx, "percent");
                            config.save();
                            ctx.getSource().sendFeedback(Text.literal(
                                    "§a[KillFlash] Яркость: " + config.maxOpacityPercent + "%"));
                            return 1;
                        })))
                .then(ClientCommandManager.literal("duration")
                    .then(ClientCommandManager.argument("ms", IntegerArgumentType.integer(50, 3000))
                        .executes(ctx -> {
                            config.durationMs = IntegerArgumentType.getInteger(ctx, "ms");
                            config.save();
                            ctx.getSource().sendFeedback(Text.literal(
                                    "§a[KillFlash] Длительность: " + config.durationMs + " мс"));
                            return 1;
                        })))
                .then(ClientCommandManager.literal("color")
                    .then(ClientCommandManager.argument("hex", StringArgumentType.word())
                        .executes(ctx -> {
                            String hex = StringArgumentType.getString(ctx, "hex").replace("#", "");
                            if (!hex.matches("(?i)[0-9a-f]{6}")) {
                                ctx.getSource().sendError(Text.literal("§cУкажите HEX из 6 символов, например FFFFFF"));
                                return 0;
                            }
                            config.colorHex = hex.toUpperCase();
                            config.save();
                            ctx.getSource().sendFeedback(Text.literal(
                                    "§a[KillFlash] Цвет: #" + config.colorHex));
                            return 1;
                        })))
                .then(ClientCommandManager.literal("playersOnly")
                    .then(ClientCommandManager.argument("value", BoolArgumentType.bool())
                        .executes(ctx -> {
                            config.playersOnly = BoolArgumentType.getBool(ctx, "value");
                            config.save();
                            ctx.getSource().sendFeedback(Text.literal(
                                    "§a[KillFlash] Только игроки: " + config.playersOnly));
                            return 1;
                        })))
            )
        );
    }
}
