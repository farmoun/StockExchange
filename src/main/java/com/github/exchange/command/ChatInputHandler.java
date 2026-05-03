package com.github.exchange.command;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.ExchangeItem;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;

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

        public ChatInputSession(ExchangeItem exchangeItem, InputStage stage, String action, BigDecimal price) {
            this.exchangeItem = exchangeItem;
            this.stage = stage;
            this.action = action;
            this.price = price;
            this.timestamp = System.currentTimeMillis();
        }
    }

    private final StockExchangePlugin plugin;
    private final Map<UUID, ChatInputSession> sessions = new HashMap<>();
    private static final long TIMEOUT_MS = 5 * 60 * 1000; // 5 minutes

    public ChatInputHandler(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    public void startInput(Player player, ExchangeItem exchangeItem, String action) {
        sessions.put(player.getUniqueId(), new ChatInputSession(
                exchangeItem, InputStage.PRICE, action, null));
        player.closeInventory();
        player.sendMessage("§a请输入价格（最小单位: " + plugin.getPriceTick() + "）：");
        player.sendMessage("§7输入 'cancel' 取消操作。");
    }

    @EventHandler
    public void onPlayerChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        ChatInputSession session = sessions.get(uuid);
        if (session == null) return;

        event.setCancelled(true);

        // Check timeout
        if (System.currentTimeMillis() - session.timestamp > TIMEOUT_MS) {
            sessions.remove(uuid);
            player.sendMessage("§c输入超时，操作已取消。");
            return;
        }

        String message = event.getMessage().trim();

        if (message.equalsIgnoreCase("cancel")) {
            sessions.remove(uuid);
            player.sendMessage("§c操作已取消。");
            return;
        }

        if (session.stage == InputStage.PRICE) {
            // Parse price
            try {
                BigDecimal price = new BigDecimal(message);
                if (price.compareTo(BigDecimal.valueOf(plugin.getMinPrice())) < 0 ||
                    price.compareTo(BigDecimal.valueOf(plugin.getMaxPrice())) > 0) {
                    player.sendMessage("§c价格必须在 " + plugin.getMinPrice() + " 到 " + plugin.getMaxPrice() + " 之间。");
                    return;
                }

                // Check price tick
                BigDecimal remainder = price.remainder(BigDecimal.valueOf(plugin.getPriceTick()));
                if (remainder.compareTo(BigDecimal.ZERO) != 0) {
                    player.sendMessage("§c价格必须是 " + plugin.getPriceTick() + " 的整数倍。");
                    return;
                }

                // Move to quantity stage
                sessions.put(uuid, new ChatInputSession(
                        session.exchangeItem, InputStage.QUANTITY, session.action, price));
                player.sendMessage("§a请输入数量（最大: " + plugin.getMaxOrderQuantity() + "）：");
                player.sendMessage("§7输入 'cancel' 取消操作。");

            } catch (NumberFormatException e) {
                player.sendMessage("§c无效的价格格式。请输入数字。");
            }
        } else if (session.stage == InputStage.QUANTITY) {
            // Parse quantity
            try {
                int quantity = Integer.parseInt(message);
                if (quantity <= 0 || quantity > plugin.getMaxOrderQuantity()) {
                    player.sendMessage("§c数量必须在 1 到 " + plugin.getMaxOrderQuantity() + " 之间。");
                    return;
                }

                sessions.remove(uuid);

                // Execute the order
                String result;
                if (session.action.equals("buy")) {
                    result = plugin.getOrderManager().placeBuyOrder(
                            player, session.exchangeItem, session.price, quantity);
                } else {
                    result = plugin.getOrderManager().placeSellOrder(
                            player, session.exchangeItem, session.price, quantity);
                }
                player.sendMessage(result);

            } catch (NumberFormatException e) {
                player.sendMessage("§c无效的数量格式。请输入整数。");
            }
        }
    }

    public void removeSession(Player player) {
        sessions.remove(player.getUniqueId());
    }
}