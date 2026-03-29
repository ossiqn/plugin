package tr.auraNefes;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.*;

public class Main extends JavaPlugin implements Listener, CommandExecutor {

    private final HashMap<UUID, String>         playerAuras      = new HashMap<>();
    private final HashMap<UUID, Integer>        playerCombos     = new HashMap<>();
    private final HashMap<UUID, Boolean>        ultimateReady    = new HashMap<>();
    private final HashMap<UUID, Long>           ultimateCooldown = new HashMap<>();
    private final HashMap<UUID, BukkitRunnable> comboResetTasks  = new HashMap<>();
    private final HashMap<UUID, BukkitRunnable> trailTasks       = new HashMap<>();

    private static final long   ULTIMATE_COOLDOWN_MS = 30_000L;
    private static final int    COMBO_RESET_TICKS     = 60;
    private static final double ULTIMATE_RADIUS       = 7.0;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        FileConfiguration cfg = getConfig();
        if (cfg.isConfigurationSection("playerAuras")) {
            for (String key : cfg.getConfigurationSection("playerAuras").getKeys(false)) {
                playerAuras.put(UUID.fromString(key), cfg.getString("playerAuras." + key));
            }
        }
        getServer().getPluginManager().registerEvents(this, this);
        getCommand("aura").setExecutor(this);
        startGlobalActionBarTask();
    }

    @Override
    public void onDisable() {
        FileConfiguration cfg = getConfig();
        for (Map.Entry<UUID, String> e : playerAuras.entrySet()) {
            cfg.set("playerAuras." + e.getKey(), e.getValue());
        }
        saveConfig();
        comboResetTasks.values().forEach(BukkitRunnable::cancel);
        trailTasks.values().forEach(BukkitRunnable::cancel);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player)) {
            sender.sendMessage(ChatColor.RED + "Sadece oyuncular kullanabilir.");
            return true;
        }
        Player p = (Player) sender;
        if (!cmd.getName().equalsIgnoreCase("aura")) return true;

        if (args.length == 2 && args[0].equalsIgnoreCase("sec")) {
            String stil = args[1].toLowerCase();
            if (!isValidAura(stil)) {
                p.sendMessage(ChatColor.RED + "Geçerli auralar: " + ChatColor.YELLOW + "ates, su, yilan, yildirim");
                return true;
            }
            playerAuras.put(p.getUniqueId(), stil);
            playerCombos.put(p.getUniqueId(), 0);
            ultimateReady.put(p.getUniqueId(), false);
            startTrailTask(p);
            p.sendMessage(getAuraColor(stil) + "✦ " + getAuraName(stil) + ChatColor.GRAY + " aurası etkinleştirildi!");
            p.playSound(p.getLocation(), getAuraSelectSound(stil), 1f, 1.2f);
            spawnAuraSelectSpiral(p, stil);
            return true;
        }

        if (args.length == 1 && args[0].equalsIgnoreCase("bilgi")) {
            String aura = playerAuras.getOrDefault(p.getUniqueId(), null);
            if (aura == null) {
                p.sendMessage(ChatColor.GRAY + "Henüz bir aura seçmediniz.");
            } else {
                int  combo = playerCombos.getOrDefault(p.getUniqueId(), 0);
                boolean ult = ultimateReady.getOrDefault(p.getUniqueId(), false);
                long cdLeft  = getRemainingCooldownSeconds(p.getUniqueId());
                p.sendMessage(getAuraColor(aura) + "━━━━━━━━━━━━━━━━━━━━");
                p.sendMessage(getAuraColor(aura) + "Aura: " + ChatColor.WHITE + getAuraName(aura));
                p.sendMessage(ChatColor.YELLOW + "Kombo: " + ChatColor.WHITE + combo + "/20");
                p.sendMessage(ChatColor.LIGHT_PURPLE + "Ultimate: " + (ult
                        ? ChatColor.GREEN + "HAZIR"
                        : cdLeft > 0
                            ? ChatColor.RED + cdLeft + "s bekleniyor"
                            : ChatColor.GRAY + "Henüz hazır değil"));
                p.sendMessage(getAuraColor(aura) + "━━━━━━━━━━━━━━━━━━━━");
            }
            return true;
        }

        p.sendMessage(ChatColor.YELLOW + "/aura sec <ates|su|yilan|yildirim>");
        p.sendMessage(ChatColor.YELLOW + "/aura bilgi");
        return true;
    }

    @EventHandler(priority = EventPriority.NORMAL)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        if (!(event.getDamager() instanceof Player)) return;
        Player attacker = (Player) event.getDamager();
        if (!playerAuras.containsKey(attacker.getUniqueId())) return;
        if (!isSword(attacker)) return;

        String aura = playerAuras.get(attacker.getUniqueId());
        Entity target = event.getEntity();

        spawnDirectionalSlash(attacker, aura);
        spawnHitBurst(target.getLocation().add(0, 1, 0), aura);
        playHitSound(attacker, aura);
        applyHitEffect(target, aura);
        incrementCombo(attacker);
    }

    @EventHandler
    public void onPlayerInteract(PlayerInteractEvent event) {
        Player p = event.getPlayer();
        if (!playerAuras.containsKey(p.getUniqueId())) return;

        org.bukkit.event.block.Action action = event.getAction();
        boolean rightClick = action == org.bukkit.event.block.Action.RIGHT_CLICK_AIR
                          || action == org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK;
        boolean leftClick  = action == org.bukkit.event.block.Action.LEFT_CLICK_AIR
                          || action == org.bukkit.event.block.Action.LEFT_CLICK_BLOCK;

        if (rightClick && p.isSneaking()) {
            if (ultimateReady.getOrDefault(p.getUniqueId(), false)) {
                triggerUltimate(p);
            } else {
                long cd = getRemainingCooldownSeconds(p.getUniqueId());
                if (cd > 0) p.sendActionBar(ChatColor.RED + "⏳ Ultimate bekleniyor: " + cd + "s");
            }
            return;
        }

        if (leftClick && isSword(p)) {
            spawnDirectionalSlash(p, playerAuras.get(p.getUniqueId()));
        }
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uid = event.getPlayer().getUniqueId();
        cancelTask(comboResetTasks, uid);
        cancelTask(trailTasks, uid);
    }

    private void incrementCombo(Player p) {
        UUID uid   = p.getUniqueId();
        int  combo = playerCombos.getOrDefault(uid, 0) + 1;
        playerCombos.put(uid, combo);
        scheduleComboReset(p);

        String aura = playerAuras.get(uid);

        if (combo == 5) {
            sendTitle(p, ChatColor.YELLOW + "✦ 5 KOMBO ✦", ChatColor.WHITE + "Güzel başlangıç!", 5, 35, 10);
            p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 0.7f, 1.4f);
        } else if (combo == 10) {
            sendTitle(p, getAuraColor(aura) + "" + ChatColor.BOLD + "⚔ 10 KOMBO ⚔",
                    ChatColor.YELLOW + "Durdurulamazsın!", 5, 45, 10);
            p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.8f, 1.6f);
        } else if (combo == 20) {
            sendTitle(p,
                    getAuraColor(aura) + "" + ChatColor.BOLD + "★ 20 KOMBO ★",
                    ChatColor.GOLD + "" + ChatColor.BOLD + "ULTIMATE HAZIR — Shift + Sağ Tık",
                    5, 60, 15);
            p.playSound(p.getLocation(), Sound.ENTITY_ENDER_DRAGON_GROWL, 0.6f, 1.8f);
            ultimateReady.put(uid, true);
            spawnUltimateReadyRing(p, aura);
        }
    }

    private void scheduleComboReset(Player p) {
        UUID uid = p.getUniqueId();
        cancelTask(comboResetTasks, uid);
        BukkitRunnable task = new BukkitRunnable() {
            @Override
            public void run() {
                int combo = playerCombos.getOrDefault(uid, 0);
                if (combo > 0) {
                    playerCombos.put(uid, 0);
                    ultimateReady.put(uid, false);
                    Player online = Bukkit.getPlayer(uid);
                    if (online != null) {
                        sendTitle(online, ChatColor.GRAY + "Kombo Kesildi",
                                ChatColor.DARK_GRAY + "Ritmi kaybettin...", 3, 25, 8);
                    }
                }
                comboResetTasks.remove(uid);
            }
        };
        task.runTaskLater(this, COMBO_RESET_TICKS);
        comboResetTasks.put(uid, task);
    }

    private void triggerUltimate(Player p) {
        UUID   uid  = p.getUniqueId();
        String aura = playerAuras.get(uid);

        ultimateReady.put(uid, false);
        playerCombos.put(uid, 0);
        ultimateCooldown.put(uid, System.currentTimeMillis());
        cancelTask(comboResetTasks, uid);

        sendTitle(p,
                getAuraColor(aura) + "" + ChatColor.BOLD + "◆ ULTIMATE ◆",
                ChatColor.LIGHT_PURPLE + getAuraName(aura) + " gücü serbest bırakıldı!",
                5, 55, 15);

        p.playSound(p.getLocation(), Sound.ENTITY_LIGHTNING_BOLT_THUNDER, 0.9f, 0.4f);
        p.playSound(p.getLocation(), getAuraSelectSound(aura), 1f, 0.7f);

        Location center = p.getLocation();
        double   damage = getUltimateDamage(aura);

        for (Entity entity : p.getNearbyEntities(ULTIMATE_RADIUS, ULTIMATE_RADIUS, ULTIMATE_RADIUS)) {
            if (!(entity instanceof LivingEntity) || entity.equals(p)) continue;
            LivingEntity living = (LivingEntity) entity;
            living.damage(damage, p);
            spawnHitBurst(living.getLocation().add(0, 1, 0), aura);
            applyUltimateEffect(living, aura, p);
        }

        playUltimateAnimation(center, aura);
    }

    private void playUltimateAnimation(Location center, String aura) {
        switch (aura) {
            case "ates":
                playFireUltimate(center);
                break;
            case "su":
                playWaterUltimate(center);
                break;
            case "yilan":
                playSnakeUltimate(center);
                break;
            case "yildirim":
                playLightningUltimate(center);
                break;
        }
    }

    private void playFireUltimate(Location center) {
        new BukkitRunnable() {
            int t = 0;
            @Override
            public void run() {
                if (t >= 20) { cancel(); return; }
                double r   = t * 0.4 + 0.5;
                int    pts = 16 + t * 2;
                for (int i = 0; i < pts; i++) {
                    double angle = (2 * Math.PI / pts) * i + t * 0.3;
                    Location loc = center.clone().add(Math.cos(angle) * r, t * 0.1, Math.sin(angle) * r);
                    center.getWorld().spawnParticle(Particle.FLAME,       loc, 4, 0.1, 0.2, 0.1, 0.05);
                    center.getWorld().spawnParticle(Particle.LAVA,        loc, 1, 0,   0,   0,   0);
                    center.getWorld().spawnParticle(Particle.SMOKE_LARGE, loc, 2, 0.1, 0.1, 0.1, 0.02);
                }
                t++;
            }
        }.runTaskTimer(this, 0L, 2L);
    }

    private void playWaterUltimate(Location center) {
        new BukkitRunnable() {
            int t = 0;
            @Override
            public void run() {
                if (t >= 24) { cancel(); return; }
                double r = 1.5 + Math.sin(t * 0.4) * 3.0;
                double y = t * 0.15;
                int   pts = 20;
                for (int i = 0; i < pts; i++) {
                    double angle = (2 * Math.PI / pts) * i - t * 0.25;
                    Location loc = center.clone().add(Math.cos(angle) * r, y, Math.sin(angle) * r);
                    center.getWorld().spawnParticle(Particle.DRIP_WATER,   loc, 6, 0.1, 0.1, 0.1, 0);
                    center.getWorld().spawnParticle(Particle.WATER_SPLASH, loc, 3, 0.2, 0.1, 0.2, 0.05);
                    center.getWorld().spawnParticle(Particle.WATER_BUBBLE, loc, 2, 0.1, 0.1, 0.1, 0);
                }
                t++;
            }
        }.runTaskTimer(this, 0L, 2L);
    }

    private void playSnakeUltimate(Location center) {
        new BukkitRunnable() {
            int t = 0;
            @Override
            public void run() {
                if (t >= 30) { cancel(); return; }
                double r = ULTIMATE_RADIUS * (t / 30.0);
                for (int arm = 0; arm < 3; arm++) {
                    double baseAngle = (2 * Math.PI / 3) * arm + t * 0.4;
                    for (int seg = 0; seg < 6; seg++) {
                        double segAngle = baseAngle + seg * 0.25;
                        double segR     = r - seg * 0.4;
                        if (segR < 0) continue;
                        Location loc = center.clone().add(
                                Math.cos(segAngle) * segR,
                                Math.sin(t * 0.3 + seg * 0.5) * 1.5,
                                Math.sin(segAngle) * segR);
                        center.getWorld().spawnParticle(Particle.SLIME,       loc, 3, 0.05, 0.05, 0.05, 0);
                        center.getWorld().spawnParticle(Particle.SPELL_WITCH, loc, 2, 0.1,  0.1,  0.1,  0.02);
                    }
                }
                t++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void playLightningUltimate(Location center) {
        new BukkitRunnable() {
            int t = 0;
            @Override
            public void run() {
                if (t >= 18) { cancel(); return; }
                double r   = t * 0.45 + 0.3;
                int    pts = 12 + t * 3;
                for (int i = 0; i < pts; i++) {
                    double angle  = (2 * Math.PI / pts) * i;
                    double jitter = (Math.random() - 0.5) * 0.6;
                    Location loc  = center.clone().add(
                            Math.cos(angle) * (r + jitter),
                            (Math.random() - 0.3) * 2.5,
                            Math.sin(angle) * (r + jitter));
                    center.getWorld().spawnParticle(Particle.FIREWORKS_SPARK, loc, 5, 0.1, 0.1, 0.1, 0.12);
                    center.getWorld().spawnParticle(Particle.CRIT_MAGIC,      loc, 3, 0.1, 0.1, 0.1, 0.08);
                    if (Math.random() < 0.2) {
                        center.getWorld().strikeLightningEffect(loc);
                    }
                }
                t++;
            }
        }.runTaskTimer(this, 0L, 2L);

        for (Entity e : center.getWorld().getNearbyEntities(center, ULTIMATE_RADIUS, ULTIMATE_RADIUS, ULTIMATE_RADIUS)) {
            if (!(e instanceof LivingEntity)) continue;
            Vector dir = e.getLocation().toVector()
                    .subtract(center.toVector())
                    .normalize().multiply(2.2).setY(1.1);
            e.setVelocity(dir);
        }
    }

    private void spawnDirectionalSlash(Player p, String aura) {
        Vector   dir = p.getLocation().getDirection().normalize();
        Location eye = p.getEyeLocation();
        Particle prt = getAuraParticle(aura);
        Particle sec = getAuraSecondaryParticle(aura);

        new BukkitRunnable() {
            int step = 0;
            @Override
            public void run() {
                if (step >= 6) { cancel(); return; }
                double   t      = (step + 1) * 0.45;
                Location loc    = eye.clone().add(dir.clone().multiply(t));
                double   spread = 0.12 + step * 0.04;
                p.getWorld().spawnParticle(prt, loc, 8, spread, spread, spread, 0.03);
                p.getWorld().spawnParticle(sec, loc, 3, spread, spread, spread, 0.02);
                Vector perp = new Vector(-dir.getZ(), 0, dir.getX()).normalize().multiply(0.25);
                p.getWorld().spawnParticle(prt, loc.clone().add(perp),      4, 0.05, 0.05, 0.05, 0.02);
                p.getWorld().spawnParticle(prt, loc.clone().subtract(perp), 4, 0.05, 0.05, 0.05, 0.02);
                step++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void spawnHitBurst(Location loc, String aura) {
        Particle prt = getAuraParticle(aura);
        Particle sec = getAuraSecondaryParticle(aura);
        loc.getWorld().spawnParticle(prt,        loc, 30, 0.35, 0.35, 0.35, 0.07);
        loc.getWorld().spawnParticle(sec,        loc, 12, 0.25, 0.25, 0.25, 0.05);
        loc.getWorld().spawnParticle(Particle.CRIT, loc, 8, 0.2,  0.2,  0.2,  0.10);
    }

    private void startTrailTask(Player p) {
        UUID uid = p.getUniqueId();
        cancelTask(trailTasks, uid);
        BukkitRunnable task = new BukkitRunnable() {
            @Override
            public void run() {
                if (!p.isOnline() || !playerAuras.containsKey(uid)) {
                    cancel();
                    trailTasks.remove(uid);
                    return;
                }
                String   aura = playerAuras.get(uid);
                Location loc  = p.getLocation().add(0, 0.15, 0);
                Particle prt  = getAuraParticle(aura);

                if (p.getVelocity().lengthSquared() > 0.01 || p.isSprinting()) {
                    p.getWorld().spawnParticle(prt, loc, 5, 0.2, 0.1, 0.2, 0.01);
                } else {
                    double angle = (System.currentTimeMillis() / 200.0) % (2 * Math.PI);
                    Location orb = loc.clone().add(Math.cos(angle) * 0.9, 0.8, Math.sin(angle) * 0.9);
                    p.getWorld().spawnParticle(prt, orb, 2, 0.05, 0.05, 0.05, 0.01);
                }
            }
        };
        task.runTaskTimer(this, 0L, 4L);
        trailTasks.put(uid, task);
    }

    private void spawnUltimateReadyRing(Player p, String aura) {
        Particle prt = getAuraParticle(aura);
        new BukkitRunnable() {
            int t = 0;
            @Override
            public void run() {
                if (t >= 30) { cancel(); return; }
                if (!p.isOnline()) { cancel(); return; }
                double angle = (2 * Math.PI / 30) * t * 3;
                Location loc = p.getLocation().add(Math.cos(angle) * 1.4, 1.1, Math.sin(angle) * 1.4);
                p.getWorld().spawnParticle(prt, loc, 4, 0.05, 0.05, 0.05, 0.02);
                t++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void spawnAuraSelectSpiral(Player p, String aura) {
        Particle prt = getAuraParticle(aura);
        new BukkitRunnable() {
            int t = 0;
            @Override
            public void run() {
                if (t >= 40) { cancel(); return; }
                double r     = 1.6 - t * 0.02;
                double y     = t * 0.06;
                double angle = t * 0.45;
                Location loc = p.getLocation().add(Math.cos(angle) * r, y, Math.sin(angle) * r);
                p.getWorld().spawnParticle(prt, loc, 5, 0.05, 0.05, 0.05, 0.02);
                t++;
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void startGlobalActionBarTask() {
        new BukkitRunnable() {
            @Override
            public void run() {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    UUID uid = p.getUniqueId();
                    if (!playerAuras.containsKey(uid)) continue;

                    String  aura  = playerAuras.get(uid);
                    int     combo = playerCombos.getOrDefault(uid, 0);
                    boolean ult   = ultimateReady.getOrDefault(uid, false);
                    long    cdSec = getRemainingCooldownSeconds(uid);

                    String ultStatus = ult
                            ? ChatColor.GOLD + "" + ChatColor.BOLD + " ★ ULTIMATE HAZIR ★"
                            : (cdSec > 0 ? ChatColor.RED + " ⏳ " + cdSec + "s" : "");

                    String line = getAuraColor(aura) + getAuraIcon(aura)
                            + " " + buildComboBar(combo)
                            + ChatColor.GRAY + " " + combo + "/20"
                            + ultStatus;

                    p.sendActionBar(line);
                }
            }
        }.runTaskTimer(this, 0L, 10L);
    }

    private String buildComboBar(int combo) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            if (i < combo) {
                if      (i < 5)  sb.append(ChatColor.YELLOW);
                else if (i < 10) sb.append(ChatColor.GOLD);
                else if (i < 15) sb.append(ChatColor.RED);
                else             sb.append(ChatColor.DARK_PURPLE);
                sb.append("█");
            } else {
                sb.append(ChatColor.DARK_GRAY).append("░");
            }
        }
        return sb.toString();
    }

    private void applyHitEffect(Entity target, String aura) {
        if (!(target instanceof LivingEntity)) return;
        LivingEntity living = (LivingEntity) target;
        switch (aura) {
            case "ates":
                target.setFireTicks(60);
                break;
            case "su":
                living.addPotionEffect(new PotionEffect(PotionEffectType.SLOW,    40, 1, false, false));
                break;
            case "yilan":
                living.addPotionEffect(new PotionEffect(PotionEffectType.POISON,  60, 0, false, false));
                break;
            case "yildirim":
                living.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 30, 0, false, false));
                break;
        }
    }

    private void applyUltimateEffect(LivingEntity target, String aura, Player owner) {
        switch (aura) {
            case "ates":
                target.setFireTicks(120);
                target.addPotionEffect(new PotionEffect(PotionEffectType.SLOW,    60, 2, false, false));
                break;
            case "su":
                target.addPotionEffect(new PotionEffect(PotionEffectType.SLOW,    100, 3, false, false));
                target.addPotionEffect(new PotionEffect(PotionEffectType.WEAKNESS, 80, 1, false, false));
                break;
            case "yilan":
                target.addPotionEffect(new PotionEffect(PotionEffectType.POISON,   120, 1, false, false));
                target.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 60, 0, false, false));
                break;
            case "yildirim":
                target.addPotionEffect(new PotionEffect(PotionEffectType.BLINDNESS, 50, 0, false, false));
                target.addPotionEffect(new PotionEffect(PotionEffectType.SLOW,       40, 4, false, false));
                Vector dir = target.getLocation().toVector()
                        .subtract(owner.getLocation().toVector())
                        .normalize().multiply(2.2).setY(1.1);
                target.setVelocity(dir);
                break;
        }
    }

    private void playHitSound(Player p, String aura) {
        switch (aura) {
            case "ates":
                p.playSound(p.getLocation(), Sound.ENTITY_BLAZE_HURT,               0.6f, 1.4f);
                break;
            case "su":
                p.playSound(p.getLocation(), Sound.ENTITY_PLAYER_SPLASH_HIGH_SPEED, 0.5f, 1.5f);
                break;
            case "yilan":
                p.playSound(p.getLocation(), Sound.ENTITY_SPIDER_HURT,              0.6f, 1.6f);
                break;
            case "yildirim":
                p.playSound(p.getLocation(), Sound.ENTITY_LIGHTNING_BOLT_IMPACT,    0.4f, 1.8f);
                break;
        }
    }

    private Sound getAuraSelectSound(String aura) {
        switch (aura) {
            case "ates":     return Sound.ENTITY_BLAZE_AMBIENT;
            case "su":       return Sound.ENTITY_ELDER_GUARDIAN_AMBIENT;
            case "yilan":    return Sound.ENTITY_SPIDER_AMBIENT;
            case "yildirim": return Sound.ENTITY_LIGHTNING_BOLT_THUNDER;
            default:         return Sound.ENTITY_PLAYER_LEVELUP;
        }
    }

    private Particle getAuraParticle(String aura) {
        switch (aura) {
            case "ates":     return Particle.FLAME;
            case "su":       return Particle.DRIP_WATER;
            case "yilan":    return Particle.SLIME;
            case "yildirim": return Particle.FIREWORKS_SPARK;
            default:         return Particle.CRIT;
        }
    }

    private Particle getAuraSecondaryParticle(String aura) {
        switch (aura) {
            case "ates":     return Particle.SMOKE_LARGE;
            case "su":       return Particle.WATER_SPLASH;
            case "yilan":    return Particle.SPELL_WITCH;
            case "yildirim": return Particle.CRIT_MAGIC;
            default:         return Particle.SMOKE_NORMAL;
        }
    }

    private ChatColor getAuraColor(String aura) {
        switch (aura) {
            case "ates":     return ChatColor.RED;
            case "su":       return ChatColor.AQUA;
            case "yilan":    return ChatColor.GREEN;
            case "yildirim": return ChatColor.YELLOW;
            default:         return ChatColor.WHITE;
        }
    }

    private String getAuraIcon(String aura) {
        switch (aura) {
            case "ates":     return "🔥";
            case "su":       return "💧";
            case "yilan":    return "🐍";
            case "yildirim": return "⚡";
            default:         return "✦";
        }
    }

    private String getAuraName(String aura) {
        switch (aura) {
            case "ates":     return "Ateş Aurası";
            case "su":       return "Su Aurası";
            case "yilan":    return "Yılan Aurası";
            case "yildirim": return "Yıldırım Aurası";
            default:         return aura;
        }
    }

    private double getUltimateDamage(String aura) {
        switch (aura) {
            case "ates":     return 10.0;
            case "su":       return 8.0;
            case "yilan":    return 9.0;
            case "yildirim": return 13.0;
            default:         return 8.0;
        }
    }

    private long getRemainingCooldownSeconds(UUID uid) {
        if (!ultimateCooldown.containsKey(uid)) return 0L;
        long remaining = ULTIMATE_COOLDOWN_MS - (System.currentTimeMillis() - ultimateCooldown.get(uid));
        return remaining > 0 ? (remaining / 1000L) + 1 : 0L;
    }

    private boolean isValidAura(String s) {
        return s.equals("ates") || s.equals("su") || s.equals("yilan") || s.equals("yildirim");
    }

    private boolean isSword(Player p) {
        if (p.getInventory().getItemInMainHand() == null) return false;
        return p.getInventory().getItemInMainHand().getType().name().endsWith("_SWORD");
    }

    private void sendTitle(Player p, String title, String sub, int fi, int stay, int fo) {
        p.sendTitle(title, sub, fi, stay, fo);
    }

    private void cancelTask(HashMap<UUID, BukkitRunnable> map, UUID uid) {
        BukkitRunnable old = map.remove(uid);
        if (old != null) old.cancel();
    }
}
