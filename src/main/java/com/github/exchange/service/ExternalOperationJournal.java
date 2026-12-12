package com.github.exchange.service;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.EscrowEntry;
import com.github.exchange.model.Order;
import com.github.exchange.util.EconomyUtil;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class ExternalOperationJournal {

    public enum Type {
        SELL_ITEM,
        BUY_MONEY,
        SYSTEM_FEE
    }

    private static final class PendingOperation {
        String id;
        Type type;
        String playerUuid;
        int orderId;
        String itemBase64;
        int quantity;
        BigDecimal amount;
        String state = "PENDING";
    }

    private final StockExchangePlugin plugin;
    private final File file;

    public ExternalOperationJournal(StockExchangePlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "pending-operations.yml");
    }

    public synchronized String beginSell(UUID playerUuid, String itemBase64, int quantity) {
        PendingOperation operation = new PendingOperation();
        operation.id = UUID.randomUUID().toString();
        operation.type = Type.SELL_ITEM;
        operation.playerUuid = playerUuid.toString();
        operation.itemBase64 = itemBase64;
        operation.quantity = quantity;
        return persist(operation) ? operation.id : null;
    }

    public synchronized String beginBuy(UUID playerUuid, BigDecimal amount) {
        PendingOperation operation = new PendingOperation();
        operation.id = UUID.randomUUID().toString();
        operation.type = Type.BUY_MONEY;
        operation.playerUuid = playerUuid.toString();
        operation.amount = amount;
        return persist(operation) ? operation.id : null;
    }

    public synchronized String beginSystemFee(UUID playerUuid, BigDecimal amount) {
        PendingOperation operation = new PendingOperation();
        operation.id = UUID.randomUUID().toString();
        operation.type = Type.SYSTEM_FEE;
        operation.playerUuid = playerUuid.toString();
        operation.amount = amount;
        return persist(operation) ? operation.id : null;
    }

    public synchronized boolean setOrderId(String id, int orderId) {
        List<PendingOperation> operations = load();
        for (PendingOperation operation : operations) {
            if (operation.id.equals(id)) {
                operation.orderId = orderId;
                return save(operations);
            }
        }
        return false;
    }

    public synchronized boolean complete(String id) {
        if (id == null) return true;
        List<PendingOperation> operations = load();
        operations.removeIf(operation -> operation.id.equals(id));
        boolean saved = save(operations);
        if (!saved) {
            plugin.getLogger().severe("Could not clear completed external operation " + id
                    + "; startup reconciliation will verify the persisted order.");
        }
        return saved;
    }

    public synchronized boolean completeCompensated(String id) {
        if (id == null) return true;
        List<PendingOperation> operations = load();
        boolean found = false;
        for (PendingOperation operation : operations) {
            if (!operation.id.equals(id)) continue;
            operation.state = "COMPENSATED";
            found = true;
            break;
        }
        if (!found || !save(operations)) {
            plugin.getLogger().severe("Could not persist COMPENSATED state for operation " + id);
            return false;
        }
        operations.removeIf(operation -> operation.id.equals(id));
        boolean removed = save(operations);
        if (!removed) {
            plugin.getLogger().severe("Operation " + id
                    + " is marked COMPENSATED but could not be removed from the journal.");
        }
        return removed;
    }

    public synchronized void recoverPendingOperations() {
        List<PendingOperation> operations = load();
        if (operations.isEmpty()) return;
        List<PendingOperation> remaining = new ArrayList<>();
        for (PendingOperation operation : operations) {
            if ("COMPENSATED".equals(operation.state)) continue;
            if (isPersistedOrder(operation)) continue;
            remaining.add(operation);
            plugin.getLogger().severe("Pending external operation requires review: "
                    + operation.id + " type=" + operation.type
                    + " player=" + operation.playerUuid
                    + " order=" + operation.orderId);
        }
        save(remaining);
    }

    public synchronized List<String> describePendingOperations() {
        List<String> result = new ArrayList<>();
        for (PendingOperation operation : load()) {
            result.add(operation.id + " | " + operation.type
                    + " | state=" + operation.state
                    + " | player=" + operation.playerUuid
                    + " | order=" + operation.orderId
                    + (operation.type == Type.SELL_ITEM
                    ? " | item=" + operation.quantity
                    : " | amount=" + operation.amount));
        }
        return result;
    }

    public synchronized boolean resolvePendingOperation(String id, boolean refund) {
        List<PendingOperation> operations = load();
        for (PendingOperation operation : operations) {
            if (!operation.id.equals(id)) continue;
            if (refund && "RESOLVING".equals(operation.state)) {
                plugin.getLogger().severe("Refusing a second refund for RESOLVING operation "
                        + id + ". Verify the asset state, then use resolve drop if already refunded.");
                return false;
            }
            operation.state = "RESOLVING";
            if (!save(operations)) return false;
            if (refund && !compensate(operation)) {
                operation.state = "PENDING";
                save(operations);
                plugin.getLogger().severe("Pending operation " + id
                        + " refund failed; record restored to PENDING. Manual review: "
                        + operation.type + " player=" + operation.playerUuid
                        + " item=" + operation.itemBase64
                        + " quantity=" + operation.quantity
                        + " amount=" + operation.amount);
                return false;
            }
            operations.remove(operation);
            return save(operations);
        }
        return false;
    }

    private boolean isPersistedOrder(PendingOperation operation) {
        if (operation.orderId <= 0) return false;
        Order order = plugin.getStorageManager().getOrder(operation.orderId);
        if (order == null || order.getStatus() == Order.OrderStatus.CANCELLED) return false;
        if (order.getStatus() == Order.OrderStatus.CLOSED
                || order.getStatus() == Order.OrderStatus.PARTIAL) {
            return true;
        }
        EscrowEntry.AssetType expected = operation.type == Type.BUY_MONEY
                ? EscrowEntry.AssetType.MONEY : EscrowEntry.AssetType.ITEM;
        return plugin.getStorageManager().getEscrow(operation.orderId, expected) != null;
    }

    private boolean compensate(PendingOperation operation) {
        if (operation.type == Type.SELL_ITEM) {
            return plugin.getStorageManager().addToWarehouse(
                    operation.playerUuid, operation.itemBase64, operation.quantity);
        }
        return EconomyUtil.deposit(
                UUID.fromString(operation.playerUuid), operation.amount);
    }

    private boolean persist(PendingOperation operation) {
        List<PendingOperation> operations = load();
        operations.add(operation);
        return save(operations);
    }

    private List<PendingOperation> load() {
        List<PendingOperation> operations = new ArrayList<>();
        if (!file.exists()) return operations;
        try {
            YamlConfiguration config = YamlConfiguration.loadConfiguration(file);
            ConfigurationSection root = config.getConfigurationSection("operations");
            if (root == null) return operations;
            for (String key : root.getKeys(false)) {
                ConfigurationSection section = root.getConfigurationSection(key);
                if (section == null) continue;
                try {
                    PendingOperation operation = new PendingOperation();
                    operation.id = key;
                    operation.type = Type.valueOf(section.getString("type"));
                    operation.playerUuid = section.getString("player_uuid");
                    operation.orderId = section.getInt("order_id", 0);
                    operation.itemBase64 = section.getString("item_base64");
                    operation.quantity = section.getInt("quantity", 0);
                    String amount = section.getString("amount");
                    operation.amount = amount == null ? BigDecimal.ZERO : new BigDecimal(amount);
                    operation.state = section.getString("state", "PENDING");
                    operations.add(operation);
                } catch (RuntimeException exception) {
                    plugin.getLogger().severe("Skipped invalid pending operation " + key);
                }
            }
        } catch (RuntimeException exception) {
            plugin.getLogger().severe("Could not load pending operation journal: "
                    + exception.getMessage());
        }
        return operations;
    }

    private boolean save(List<PendingOperation> operations) {
        YamlConfiguration config = new YamlConfiguration();
        ConfigurationSection root = config.createSection("operations");
        for (PendingOperation operation : operations) {
            ConfigurationSection section = root.createSection(operation.id);
            section.set("type", operation.type.name());
            section.set("player_uuid", operation.playerUuid);
            section.set("order_id", operation.orderId);
            section.set("item_base64", operation.itemBase64);
            section.set("quantity", operation.quantity);
            section.set("amount", operation.amount == null ? null : operation.amount.toString());
            section.set("state", operation.state);
        }
        File temporary = null;
        try {
            temporary = File.createTempFile(file.getName(), ".tmp", plugin.getDataFolder());
            Files.write(temporary.toPath(),
                    config.saveToString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(temporary.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (Exception exception) {
            plugin.getLogger().severe("Could not persist pending operation journal: "
                    + exception.getMessage());
            return false;
        } finally {
            if (temporary != null && temporary.exists()) temporary.delete();
        }
    }
}
