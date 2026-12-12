package com.github.exchange.command;

import com.github.exchange.StockExchangePlugin;
import org.bukkit.command.CommandSender;

import java.util.Arrays;
import java.util.List;

public class AnnouncementCommandHandler {

    private final StockExchangePlugin plugin;

    public AnnouncementCommandHandler(StockExchangePlugin plugin) {
        this.plugin = plugin;
    }

    public boolean handleAdmin(CommandSender sender, String[] args) {
        if (!sender.hasPermission("exchange.admin")) {
            sender.sendMessage("§c你没有权限执行此操作。");
            return true;
        }
        if (args.length < 3) {
            sender.sendMessage("§c用法: /se announce <add|edit|del> ...");
            return true;
        }

        String action = args[1].toLowerCase();
        switch (action) {
            case "add":
                add(sender, args);
                break;
            case "addline":
                addLine(sender, args);
                break;
            case "delline":
            case "popline":
                deleteLine(sender, args);
                break;
            case "edit":
                edit(sender, args);
                break;
            case "del":
            case "delete":
            case "remove":
                delete(sender, args);
                break;
            default:
                sender.sendMessage("§c用法: /se announce <add|addline|edit|del|delline> ...");
                break;
        }
        return true;
    }

    public boolean list(CommandSender sender) {
        if (!sender.hasPermission("exchange.info")) {
            sender.sendMessage("§c你没有权限执行此操作。");
            return true;
        }
        List<String> announcements = plugin.getAnnouncements();
        if (announcements.isEmpty()) {
            sender.sendMessage("§7当前没有公告。");
            return true;
        }
        sender.sendMessage("§6===== 公告列表 =====");
        for (int i = 0; i < announcements.size(); i++) {
            sender.sendMessage("§e#" + (i + 1) + " §f" + announcements.get(i));
        }
        return true;
    }

    private void add(CommandSender sender, String[] args) {
        String content = join(args, 2);
        if (content.isEmpty()) {
            sender.sendMessage("§c用法: /se announce add <内容>");
            return;
        }
        int id = plugin.addAnnouncement(content);
        sender.sendMessage("§a公告已创建，ID: " + id);
    }

    private void addLine(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage("§c用法: /se announce addline <ID> <内容>");
            return;
        }
        int id = parseId(sender, args[2]);
        if (id <= 0) return;
        List<String> announcements = plugin.getAnnouncements();
        if (id > announcements.size()) {
            sender.sendMessage("§c公告ID不存在: " + id);
            return;
        }
        String content = join(args, 3);
        if (content.isEmpty()) {
            sender.sendMessage("§c内容不能为空。");
            return;
        }
        plugin.editAnnouncement(id, announcements.get(id - 1) + "\n" + content);
        sender.sendMessage("§a公告 #" + id + " 已追加一行。");
    }

    private void deleteLine(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("§c用法: /se announce delline <ID>");
            return;
        }
        int id = parseId(sender, args[2]);
        if (id <= 0) return;
        List<String> announcements = plugin.getAnnouncements();
        if (id > announcements.size()) {
            sender.sendMessage("§c公告ID不存在: " + id);
            return;
        }
        String[] lines = announcements.get(id - 1).split("\\n");
        if (lines.length <= 1) {
            sender.sendMessage("§c该公告只有一行，无法再删除最下方一行。");
            return;
        }
        StringBuilder content = new StringBuilder();
        for (int i = 0; i < lines.length - 1; i++) {
            if (i > 0) content.append('\n');
            content.append(lines[i]);
        }
        plugin.editAnnouncement(id, content.toString());
        sender.sendMessage("§a公告 #" + id + " 已删除最下方一行。");
    }

    private void edit(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage("§c用法: /se announce edit <ID> <内容>");
            return;
        }
        int id = parseId(sender, args[2]);
        if (id <= 0) return;
        String content = join(args, 3);
        if (content.isEmpty()) {
            sender.sendMessage("§c内容不能为空。");
            return;
        }
        sender.sendMessage(plugin.editAnnouncement(id, content)
                ? "§a公告 #" + id + " 已更新。"
                : "§c公告ID不存在: " + id);
    }

    private void delete(CommandSender sender, String[] args) {
        if (args.length < 3) {
            sender.sendMessage("§c用法: /se announce del <ID>");
            return;
        }
        int id = parseId(sender, args[2]);
        if (id <= 0) return;
        sender.sendMessage(plugin.deleteAnnouncement(id)
                ? "§a公告 #" + id + " 已删除。"
                : "§c公告ID不存在: " + id);
    }

    private int parseId(CommandSender sender, String value) {
        try {
            int id = Integer.parseInt(value);
            if (id < 1) {
                sender.sendMessage("§c公告ID必须是正整数。");
                return -1;
            }
            return id;
        } catch (NumberFormatException exception) {
            sender.sendMessage("§c公告ID必须是数字。");
            return -1;
        }
    }

    private String join(String[] args, int start) {
        return String.join(" ", Arrays.copyOfRange(args, start, args.length)).trim();
    }
}
