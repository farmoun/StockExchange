package com.github.exchange.command;

import com.github.exchange.StockExchangePlugin;
import com.github.exchange.model.ExchangeItem;
import com.github.exchange.service.ReconciliationReport;
import com.github.exchange.storage.FileStorageManager;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

public class AdminCommandHandler {

    private final StockExchangePlugin plugin;

    public AdminCommandHandler(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    public boolean handle(CommandSender sender, String[] args) {
        if (!sender.hasPermission("exchange.admin")) {
            sender.sendMessage("§c你没有权限执行此操作。");
            return true;
        }
        if (args.length < 2) {
            sender.sendMessage("§c用法: /se admin <diagnostics|reconcile|pending|resolve|backup|warehouse|grant|expire> ...");
            return true;
        }

        String action = args[1].toLowerCase();
        if ("diagnostics".equals(action)) {
            diagnostics(sender);
            return true;
        }
        if ("reconcile".equals(action)) {
            reconcile(sender);
            return true;
        }
        if ("backup".equals(action)) {
            backup(sender);
            return true;
        }
        if ("pending".equals(action)) {
            pending(sender);
            return true;
        }
        if ("resolve".equals(action)) {
            resolvePending(sender, args);
            return true;
        }
        if ("warehouse".equals(action)) {
            warehouse(sender, args);
            return true;
        }
        if ("grant".equals(action)) {
            grant(sender, args);
            return true;
        }
        if ("expire".equals(action)) {
            int expired = plugin.getOrderManager().expireOrders();
            sender.sendMessage("§a已回收 §f" + expired + " §a个过期订单。");
            return true;
        }
        sender.sendMessage("§c未知管理员操作: " + action);
        return true;
    }

    private void diagnostics(CommandSender sender) {
        sender.sendMessage("§6===== StockExchange 诊断 =====");
        sender.sendMessage("§7存储状态: "
                + (plugin.isStorageAvailable() ? "§a可用" : "§c不可用"));
        sender.sendMessage("§7品种数: §f" + plugin.getItemManager().getAllItems().size());
        sender.sendMessage("§7活动订单: §f"
                + plugin.getStorageManager().getAllActiveOrders().size());
        sender.sendMessage("§7旧共享仓库条目: §f"
                + plugin.getStorageManager().getLegacyWarehouseSnapshot().size());
    }

    private void reconcile(CommandSender sender) {
        ReconciliationReport report = plugin.getReconciliationService().reconcile();
        sender.sendMessage("§6===== 资产对账 =====");
        sender.sendMessage("§7活动订单: §f" + report.getActiveOrders());
        sender.sendMessage("§7托管记录: §f" + report.getEscrowEntries());
        if (report.isHealthy()) {
            sender.sendMessage("§a对账通过，未发现孤立或不足的托管。");
            return;
        }
        sender.sendMessage("§c发现 " + report.getIssues().size() + " 个问题：");
        for (String issue : report.getIssues()) {
            sender.sendMessage("§c- " + issue);
        }
    }

    private void backup(CommandSender sender) {
        if (!(plugin.getStorageManager() instanceof FileStorageManager)) {
            sender.sendMessage("§e手动 ZIP 备份仅适用于 FILE 存储。");
            return;
        }
        try {
            sender.sendMessage("§a备份已创建: §f"
                    + plugin.getBackupService().backupNow().getName());
        } catch (Exception exception) {
            sender.sendMessage("§c备份失败: " + exception.getMessage());
        }
    }

    private void pending(CommandSender sender) {
        java.util.List<String> pending = plugin.getExternalOperationJournal()
                .describePendingOperations();
        if (pending.isEmpty()) {
            sender.sendMessage("§a没有待处理的外部操作。");
            return;
        }
        sender.sendMessage("§6===== 待处理外部操作 =====");
        for (String entry : pending) sender.sendMessage("§e" + entry);
    }

    private void resolvePending(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage("§c用法: /se admin resolve <ID> <refund|drop>");
            return;
        }
        boolean refund = "refund".equalsIgnoreCase(args[3]);
        if (!refund && !"drop".equalsIgnoreCase(args[3])) {
            sender.sendMessage("§c处理方式必须是 refund 或 drop。");
            return;
        }
        boolean success = plugin.getExternalOperationJournal()
                .resolvePendingOperation(args[2], refund);
        sender.sendMessage(success ? "§a待处理操作已解决。"
                : "§c处理失败，请检查日志。");
    }

    private void warehouse(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage("§c用法: /se admin warehouse <玩家> <品种ID>");
            return;
        }
        try {
            OfflinePlayer target = Bukkit.getOfflinePlayer(args[2]);
            int itemId = Integer.parseInt(args[3]);
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item == null) {
                sender.sendMessage("§c品种不存在。");
                return;
            }
            int quantity = plugin.getStorageManager().getWarehouseQuantity(
                    target.getUniqueId().toString(), item.getItemBase64());
            sender.sendMessage("§7玩家 §f" + target.getName() + " §7品种 §f#" + itemId
                    + " §7仓库数量: §f" + quantity);
        } catch (NumberFormatException exception) {
            sender.sendMessage("§c品种ID必须是数字。");
        }
    }

    private void grant(CommandSender sender, String[] args) {
        if (args.length < 5) {
            sender.sendMessage("§c用法: /se admin grant <玩家> <品种ID> <数量>");
            return;
        }
        try {
            OfflinePlayer target = Bukkit.getOfflinePlayer(args[2]);
            int itemId = Integer.parseInt(args[3]);
            int quantity = Integer.parseInt(args[4]);
            if (quantity <= 0 || quantity > plugin.getMaxOrderQuantity() * 36) {
                sender.sendMessage("§c数量超出允许范围。");
                return;
            }
            ExchangeItem item = plugin.getItemManager().getItem(itemId);
            if (item == null) {
                sender.sendMessage("§c品种不存在。");
                return;
            }
            boolean added = plugin.getStorageManager().addToWarehouse(
                    target.getUniqueId().toString(), item.getItemBase64(), quantity);
            sender.sendMessage(added
                    ? "§a已发放 §f" + quantity + " §a个品种 #" + itemId
                    + " 到 " + target.getName() + " 的仓库。"
                    : "§c发放失败，请检查存储日志。");
        } catch (NumberFormatException exception) {
            sender.sendMessage("§c品种ID和数量必须是数字。");
        }
    }
}
