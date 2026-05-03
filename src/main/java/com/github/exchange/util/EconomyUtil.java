package com.github.exchange.util;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;

import java.math.BigDecimal;
import java.util.UUID;

public class EconomyUtil {

    private static Economy economy;

    public static void init(Economy eco) {
        economy = eco;
    }

    public static boolean hasBalance(UUID uuid, BigDecimal amount) {
        OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
        return economy.has(player, amount.doubleValue());
    }

    public static boolean withdraw(UUID uuid, BigDecimal amount) {
        OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
        return economy.withdrawPlayer(player, amount.doubleValue()).transactionSuccess();
    }

    public static boolean deposit(UUID uuid, BigDecimal amount) {
        OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
        return economy.depositPlayer(player, amount.doubleValue()).transactionSuccess();
    }

    public static BigDecimal getBalance(UUID uuid) {
        OfflinePlayer player = Bukkit.getOfflinePlayer(uuid);
        return BigDecimal.valueOf(economy.getBalance(player));
    }
}