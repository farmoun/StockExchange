package com.github.exchange.command;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.domain.ExchangeRules;
import com.github.exchange.model.ExchangeItem;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

public class ChatInputHandler implements Listener {

    public enum InputStage {
        PRICE,
        QUANTITY
    }

    public static class ChatInputSession {
        public final ExchangeItem exchangeItem;
        public final InputStage stage;
        public final String action; // "buy" or "sell"
        public final BigDecimal price;
        public final long timestamp;
        public final long generation;

        public ChatInputSession(ExchangeItem exchangeItem, InputStage stage,
                                String action, BigDecimal price, long generation) {
            this.exchangeItem = exchangeItem;
            this.stage = stage;
            this.action = action;
            this.price = price;
            this.timestamp = System.currentTimeMillis();
            this.generation = generation;
        }
    }

    private final StockExchangePlugin plugin;
    private final Map<UUID, ChatInputSession> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, ChatInputSession> pendingExecutions = new ConcurrentHashMap<>();
    private final Map<UUID, Long> sessionGenerations = new ConcurrentHashMap<>();
    private final AtomicLong nextGeneration = new AtomicLong();
    private static final long TIMEOUT_MS = 5 * 60 * 1000; // 5 minutes

    public ChatInputHandler(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    public void startInput(Player player, ExchangeItem exchangeItem, String action) {
        if (player == null || exchangeItem == null || !plugin.isEnabled()) return;
        long generation = nextGeneration.incrementAndGet();
        pendingExecutions.remove(player.getUniqueId());
        sessionGenerations.put(player.getUniqueId(), generation);
        sessions.put(player.getUniqueId(), new ChatInputSession(
                exchangeItem, InputStage.PRICE, action, null, generation));
        player.closeInventory();
        player.sendMessage("§a请输入价格（最小单位: " + plugin.getPriceTick() + "）：");
        player.sendMessage("§7输入 'cancel' 取消操作。");
    }

    @EventHandler
    public void onPlayerChat(AsyncPlayerChatEvent event) {
        if (!plugin.isEnabled()) {
            clearAllSessions();
            return;
        }
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        ChatInputSession session = sessions.get(uuid);
        if (session == null) return;

        event.setCancelled(true);

        // Check timeout
        if (System.currentTimeMillis() - session.timestamp > TIMEOUT_MS) {
            sessions.remove(uuid, session);
            sessionGenerations.remove(uuid, session.generation);
            player.sendMessage("§c输入超时，操作已取消。");
            return;
        }

        String message = event.getMessage().trim();

        if (message.equalsIgnoreCase("cancel")) {
            sessions.remove(uuid, session);
            sessionGenerations.remove(uuid, session.generation);
            player.sendMessage("§c操作已取消。");
            return;
        }

        if (session.stage == InputStage.PRICE) {
            try {
                BigDecimal price = new BigDecimal(message);
                ExchangeRules.ValidationResult validation = ExchangeRules.validatePrice(
                        price,
                        BigDecimal.valueOf(plugin.getMinPrice()),
                        BigDecimal.valueOf(plugin.getMaxPrice()),
                        BigDecimal.valueOf(plugin.getPriceTick()));
                if (!validation.isValid()) {
                    sendMain(player, "§c" + validation.getMessage());
                    return;
                }

                ChatInputSession next = new ChatInputSession(
                        session.exchangeItem, InputStage.QUANTITY,
                        session.action, price, session.generation);
                if (!sessions.replace(uuid, session, next)) return;
                sendMain(player, "§a请输入数量（最大: " + plugin.getMaxOrderQuantity() + "）：");
                sendMain(player, "§7输入 'cancel' 取消操作。");

            } catch (NumberFormatException e) {
                sendMain(player, "§c无效的价格格式。请输入数字。");
            }
        } else if (session.stage == InputStage.QUANTITY) {
            try {
                int quantity = Integer.parseInt(message);
                ExchangeRules.ValidationResult validation =
                        ExchangeRules.validateQuantity(quantity, plugin.getMaxOrderQuantity());
                if (!validation.isValid()) {
                    sendMain(player, "§c" + validation.getMessage());
                    return;
                }

                if (!sessions.remove(uuid, session)) {
                    return;
                }
                if (!plugin.isEnabled()) {
                    removeSession(uuid);
                    return;
                }
                pendingExecutions.put(uuid, session);
                try {
                    Bukkit.getScheduler().runTask(plugin, () -> {
                        boolean wasPending = pendingExecutions.remove(uuid, session);
                        if (!wasPending || !isCurrent(uuid, session)
                                || !plugin.isEnabled()) {
                            return;
                        }
                        sessionGenerations.remove(uuid, session.generation);
                        Player online = Bukkit.getPlayer(uuid);
                        if (online == null || !online.isOnline()) return;
                        String requiredPermission = "buy".equals(session.action)
                                ? "exchange.buy" : "exchange.sell";
                        if (!online.hasPermission(requiredPermission)) {
                            online.sendMessage("§c你没有权限执行此操作。");
                            return;
                        }
                        String result;
                        if ("buy".equals(session.action)) {
                            result = plugin.getOrderManager().placeBuyOrder(
                                    online, session.exchangeItem, session.price, quantity);
                        } else {
                            result = plugin.getOrderManager().placeSellOrder(
                                    online, session.exchangeItem, session.price, quantity);
                        }
                        online.sendMessage(result);
                    });
                } catch (IllegalStateException exception) {
                    removeSession(uuid);
                }

            } catch (NumberFormatException e) {
                sendMain(player, "§c无效的数量格式。请输入整数。");
            }
        }
    }

    public void removeSession(Player player) {
        if (player != null) removeSession(player.getUniqueId());
    }

    public void removeSession(UUID uuid) {
        if (uuid == null) return;
        sessions.remove(uuid);
        pendingExecutions.remove(uuid);
        sessionGenerations.remove(uuid);
    }

    public void clearAllSessions() {
        sessions.clear();
        pendingExecutions.clear();
        sessionGenerations.clear();
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        removeSession(event.getPlayer());
    }

    @EventHandler
    public void onPlayerKick(PlayerKickEvent event) {
        removeSession(event.getPlayer());
    }

    public void cleanupExpiredSessions() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, ChatInputSession> entry : sessions.entrySet()) {
            ChatInputSession session = entry.getValue();
            if (now - session.timestamp <= TIMEOUT_MS) continue;
            if (sessions.remove(entry.getKey(), session)) {
                sessionGenerations.remove(entry.getKey(), session.generation);
            }
        }
    }

    private boolean isCurrent(UUID uuid, ChatInputSession session) {
        Long generation = sessionGenerations.get(uuid);
        return generation != null && generation.longValue() == session.generation;
    }

    private void sendMain(Player player, String message) {
        if (!plugin.isEnabled()) return;
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline()) player.sendMessage(message);
            });
        } catch (IllegalStateException ignored) {
            removeSession(player);
        }
    }
}
