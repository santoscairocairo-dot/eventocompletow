package br.evento;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;

public class Main extends JavaPlugin implements Listener {
    private static final List<String> JOGOS = List.of("tntrun", "spleef", "lava", "pvp", "parkour", "roleta");
    private static final Material[] CORES = {Material.RED_WOOL, Material.BLUE_WOOL, Material.LIME_WOOL,
            Material.YELLOW_WOOL, Material.PURPLE_WOOL, Material.ORANGE_WOOL, Material.WHITE_WOOL, Material.BLACK_WOOL};
    private static final String[] NOMES = {"VERMELHO", "AZUL", "VERDE", "AMARELO", "ROXO", "LARANJA", "BRANCO", "PRETO"};

    private record Salvo(ItemStack[] itens, Location local, GameMode modo, double vida, int fome) {}

    private final Map<UUID, Salvo> salvos = new HashMap<>();
    private final Set<UUID> vivos = new HashSet<>();
    private final Map<UUID, Location> checkpoints = new HashMap<>();
    private final Map<Location, BlockData> copia = new HashMap<>();
    private final Random random = new Random();

    private record Menu(String tipo, String jogo) implements InventoryHolder {
        @Override public Inventory getInventory() { return null; }
    }
    private static final int[][] TAMANHOS = {{10,10},{20,20},{25,20},{25,25},{30,30},{40,40},{50,50}};
    private static final Material[] ICONES = {Material.TNT, Material.DIAMOND_SHOVEL, Material.LAVA_BUCKET,
            Material.IRON_SWORD, Material.FEATHER, Material.WHITE_WOOL};
    private boolean gerada;       // arena criada pelo menu (apagada no fim)

    private String jogo;          // null = nenhum evento aberto
    private boolean rodando;
    private int inicial;
    private Location min, max, spawn;
    private BukkitRunnable loop;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        getCommand("evento").setExecutor(this);
    }

    @Override
    public void onDisable() { encerrar(null); }

    // ---------- comandos ----------
    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] a) {
        if (!(sender instanceof Player p)) return false;
        if (a.length == 0) {
            if (p.hasPermission("evento.admin")) menuPrincipal(p); else p.sendMessage("Use /evento entrar");
            return true;
        }
        String acao = a[0].toLowerCase();
        if (acao.equals("entrar")) { entrar(p); return true; }
        if (acao.equals("sair")) { sair(p); return true; }
        if (!p.hasPermission("evento.admin")) { p.sendMessage("Sem permissão."); return true; }

        if (acao.equals("parar")) { encerrar("Evento cancelado."); return true; }
        if (acao.equals("wl")) {
            if (a.length == 3 && (a[1].equalsIgnoreCase("add") || a[1].equalsIgnoreCase("remove"))) {
                List<String> l = getConfig().getStringList("whitelist");
                l.remove(a[2].toLowerCase());
                if (a[1].equalsIgnoreCase("add")) l.add(a[2].toLowerCase());
                getConfig().set("whitelist", l);
                saveConfig();
            }
            p.sendMessage("Whitelist: " + getConfig().getStringList("whitelist"));
            return true;
        }
        if (acao.equals("kit")) {
            getConfig().set("kit", Arrays.asList(p.getInventory().getContents()));
            saveConfig();
            p.sendMessage("Kit PvP salvo com o seu inventário.");
            return true;
        }
        if (a.length < 2 || !JOGOS.contains(a[1].toLowerCase())) {
            p.sendMessage("Jogos: " + String.join(", ", JOGOS));
            return true;
        }
        String nome = a[1].toLowerCase();
        switch (acao) {
            case "pos1", "pos2", "spawn" -> {
                getConfig().set("arenas." + nome + "." + acao, p.getLocation());
                saveConfig();
                p.sendMessage(acao + " de " + nome + " salvo.");
            }
            case "abrir" -> abrir(p, nome);
            case "iniciar" -> {
                if (!nome.equals(jogo)) p.sendMessage("Abra primeiro: /evento abrir " + nome);
                else iniciar(p);
            }
            default -> { return false; }
        }
        return true;
    }

    private void abrir(Player p, String nome) {
        if (jogo != null) { p.sendMessage("Já existe um evento aberto."); return; }
        Location a = getConfig().getLocation("arenas." + nome + ".pos1");
        Location b = getConfig().getLocation("arenas." + nome + ".pos2");
        Location s = getConfig().getLocation("arenas." + nome + ".spawn");
        if (a == null || b == null || s == null || !a.getWorld().equals(b.getWorld()) || !a.getWorld().equals(s.getWorld())) {
            p.sendMessage("Defina pos1, pos2 e spawn no mesmo mundo.");
            return;
        }
        min = new Location(a.getWorld(), Math.min(a.getBlockX(), b.getBlockX()), Math.min(a.getBlockY(), b.getBlockY()), Math.min(a.getBlockZ(), b.getBlockZ()));
        max = new Location(a.getWorld(), Math.max(a.getBlockX(), b.getBlockX()), Math.max(a.getBlockY(), b.getBlockY()), Math.max(a.getBlockZ(), b.getBlockZ()));
        long volume = (max.getBlockX() - min.getBlockX() + 1L) * (max.getBlockY() - min.getBlockY() + 1L) * (max.getBlockZ() - min.getBlockZ() + 1L);
        if (volume > 300_000) { p.sendMessage("Arena grande demais (máx. 300 mil blocos)."); return; }
        spawn = s;
        gerada = false;
        jogo = nome;
        Bukkit.broadcast(Component.text("Evento " + nome + " aberto! Use /evento entrar"));
    }

    private void entrar(Player p) {
        if (jogo == null || rodando) { p.sendMessage("Nenhum evento aceitando jogadores."); return; }
        if (p.isDead() || salvos.containsKey(p.getUniqueId())) return;
        if (getConfig().getBoolean("whitelist-on") && !getConfig().getStringList("whitelist").contains(p.getName().toLowerCase())) {
            p.sendMessage("Você não está na whitelist do evento.");
            return;
        }
        salvos.put(p.getUniqueId(), new Salvo(p.getInventory().getContents().clone(), p.getLocation(), p.getGameMode(), p.getHealth(), p.getFoodLevel()));
        vivos.add(p.getUniqueId());
        p.getInventory().clear();
        p.setGameMode(GameMode.SURVIVAL);
        p.setFoodLevel(20);
        p.teleport(spawn);
    }

    private void sair(Player p) {
        Salvo s = salvos.remove(p.getUniqueId());
        if (s == null) return;
        vivos.remove(p.getUniqueId());
        checkpoints.remove(p.getUniqueId());
        p.getInventory().setContents(s.itens());
        p.setGameMode(s.modo());
        p.setHealth(s.vida());
        p.setFoodLevel(s.fome());
        p.setFireTicks(0);
        p.setFallDistance(0);
        p.teleport(s.local());
    }

    // ---------- partida ----------
    private void iniciar(Player admin) {
        if (rodando || vivos.isEmpty()) { admin.sendMessage("Já começou ou não há jogadores."); return; }
        rodando = true;
        inicial = vivos.size();
        for (int x = min.getBlockX(); x <= max.getBlockX(); x++)
            for (int y = min.getBlockY(); y <= max.getBlockY(); y++)
                for (int z = min.getBlockZ(); z <= max.getBlockZ(); z++) {
                    Block b = min.getWorld().getBlockAt(x, y, z);
                    copia.put(b.getLocation(), b.getBlockData());
                }
        if (jogo.equals("roleta")) pintarPiso();

        loop = new BukkitRunnable() {
            int tick = 0, camada = min.getBlockY(), fase = 0, cor = 0;
            int tempo = getConfig().getInt("roleta-segundos") * 20;
            int proximo = 100; // 5 segundos de preparação

            @Override
            public void run() {
                tick++;
                if (tick < 100) {
                    if (tick % 20 == 1) avisar("Começa em " + (5 - tick / 20));
                    return;
                }
                if (tick == 100) { avisar("VALENDO!"); equipar(); }

                for (UUID id : new ArrayList<>(vivos)) {
                    Player p = Bukkit.getPlayer(id);
                    if (p != null && rodando) checar(p);
                }
                if (!rodando) return;

                if (jogo.equals("lava") && tick % (getConfig().getInt("lava-segundos-por-camada") * 20) == 0 && camada <= max.getBlockY()) {
                    for (int x = min.getBlockX(); x <= max.getBlockX(); x++)
                        for (int z = min.getBlockZ(); z <= max.getBlockZ(); z++) {
                            Block b = min.getWorld().getBlockAt(x, camada, z);
                            if (b.isEmpty() || b.isReplaceable()) b.setType(Material.LAVA, false);
                        }
                    camada++;
                }
                if (jogo.equals("roleta") && tick >= proximo) {
                    if (fase == 0) {          // sorteia a cor
                        cor = random.nextInt(CORES.length);
                        avisar(NOMES[cor]);
                        for (UUID id : vivos) {
                            Player p = Bukkit.getPlayer(id);
                            if (p != null) for (int i = 0; i < 9; i++) p.getInventory().setItem(i, new ItemStack(CORES[cor]));
                        }
                        proximo = tick + tempo;
                    } else if (fase == 1) {   // derruba as outras cores
                        forPiso(b -> { if (b.getType() != CORES[cor]) b.setType(Material.AIR, false); });
                        proximo = tick + 60;
                    } else {                  // repinta
                        pintarPiso();
                        tempo = Math.max(30, tempo - 10);
                        proximo = tick + 40;
                    }
                    fase = (fase + 1) % 3;
                }
            }
        };
        loop.runTaskTimer(this, 1, 1);
    }

    private void equipar() {
        for (UUID id : vivos) {
            Player p = Bukkit.getPlayer(id);
            if (p == null) continue;
            if (jogo.equals("spleef")) p.getInventory().addItem(new ItemStack(Material.DIAMOND_SHOVEL));
            if (jogo.equals("lava")) {
                var inv = p.getInventory();
                inv.setHelmet(new ItemStack(Material.IRON_HELMET));
                inv.setChestplate(new ItemStack(Material.IRON_CHESTPLATE));
                inv.setLeggings(new ItemStack(Material.IRON_LEGGINGS));
                inv.setBoots(new ItemStack(Material.IRON_BOOTS));
                inv.addItem(new ItemStack(Material.IRON_SWORD), new ItemStack(Material.WHITE_WOOL, 64),
                        new ItemStack(Material.COOKED_BEEF, 32));
            }
            if (jogo.equals("pvp")) {
                List<?> kit = getConfig().getList("kit");
                if (kit != null) {
                    ItemStack[] itens = kit.stream().map(i -> i == null ? null : ((ItemStack) i).clone()).toArray(ItemStack[]::new);
                    p.getInventory().setContents(itens);
                }
            }
        }
    }

    private void checar(Player p) {
        Location l = p.getLocation();
        boolean caiu = !l.getWorld().equals(min.getWorld()) || l.getY() < min.getY();
        if (jogo.equals("parkour")) {
            if (caiu) {
                p.setFallDistance(0);
                p.teleport(checkpoints.getOrDefault(p.getUniqueId(), spawn));
                return;
            }
            Material m = l.getBlock().getType();
            if (m == Material.LIGHT_WEIGHTED_PRESSURE_PLATE) checkpoints.put(p.getUniqueId(), l.clone());
            if (m == Material.HEAVY_WEIGHTED_PRESSURE_PLATE) encerrar(p.getName() + " venceu o parkour!");
            return;
        }
        if (caiu || (jogo.equals("lava") && p.isInLava())) { eliminar(p); return; }
        if (jogo.equals("tntrun")) {
            for (double dx : new double[]{-0.3, 0.3})
                for (double dz : new double[]{-0.3, 0.3}) {
                    Block b = l.clone().add(dx, -0.1, dz).getBlock();
                    if (b.isEmpty() || !dentro(b)) continue;
                    Bukkit.getScheduler().runTaskLater(this, () -> {
                        if (!rodando || !"tntrun".equals(jogo)) return;
                        b.setType(Material.AIR, false);
                        Block baixo = b.getRelative(0, -1, 0);
                        if (baixo.getType() == Material.TNT && dentro(baixo)) baixo.setType(Material.AIR, false);
                    }, getConfig().getInt("tntrun-atraso-ticks"));
                }
        }
    }

    private void eliminar(Player p) {
        if (!vivos.contains(p.getUniqueId())) return;
        sair(p);
        Bukkit.broadcast(Component.text(p.getName() + " foi eliminado!"));
        conferirFim();
    }

    private void conferirFim() {
        if (!rodando || jogo.equals("parkour") && !vivos.isEmpty()) return;
        if (vivos.size() > 1 || (inicial == 1 && vivos.size() == 1)) return;
        Player v = vivos.isEmpty() ? null : Bukkit.getPlayer(vivos.iterator().next());
        encerrar(v == null ? "Evento encerrado sem vencedor." : v.getName() + " venceu o " + jogo + "!");
    }

    private void encerrar(String mensagem) {
        if (jogo == null) return;
        rodando = false;
        jogo = null;
        if (loop != null) { loop.cancel(); loop = null; }
        for (UUID id : new ArrayList<>(salvos.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) sair(p);
        }
        copia.forEach((l, d) -> l.getBlock().setBlockData(d, false));
        copia.clear();
        if (gerada) {
            for (int x = min.getBlockX(); x <= max.getBlockX(); x++)
                for (int y = min.getBlockY(); y <= max.getBlockY(); y++)
                    for (int z = min.getBlockZ(); z <= max.getBlockZ(); z++)
                        min.getWorld().getBlockAt(x, y, z).setType(Material.AIR, false);
            gerada = false;
        }
        salvos.clear();
        vivos.clear();
        checkpoints.clear();
        if (mensagem != null) Bukkit.broadcast(Component.text(mensagem));
    }

    // ---------- arena automática ----------
    private void bloco(int x, int y, int z, Material m) {
        min.getWorld().getBlockAt(min.getBlockX() + x, y, min.getBlockZ() + z).setType(m, false);
    }

    private void gerar(Player p, String nome, int largura, int comprimento) {
        if (jogo != null) { p.sendMessage("Já existe um evento aberto. Use /evento parar"); return; }
        World w = p.getWorld();
        int x0 = p.getLocation().getBlockX() + 2, z0 = p.getLocation().getBlockZ() + 2;
        int y = p.getLocation().getBlockY() + 10;
        int altura = nome.equals("lava") ? 50 : 9;
        if (y + altura + 1 >= w.getMaxHeight()) { p.sendMessage("Muito alto, desça um pouco."); return; }
        boolean fechada = nome.equals("lava") || nome.equals("pvp");
        int base = fechada ? y : y - 4;
        for (int x = 0; x < largura; x++)
            for (int h = base; h <= y + altura; h++)
                for (int z = 0; z < comprimento; z++)
                    if (!w.getBlockAt(x0 + x, h, z0 + z).isEmpty()) {
                        p.sendMessage("Tem blocos no local da arena. Vá para uma área aberta.");
                        return;
                    }
        min = new Location(w, x0, base, z0);
        max = new Location(w, x0 + largura - 1, y + altura, z0 + comprimento - 1);
        spawn = new Location(w, x0 + largura / 2 + 0.5, y + 1, z0 + comprimento / 2 + 0.5);

        if (nome.equals("parkour")) {
            List<int[]> caminho = new ArrayList<>();
            boolean ida = true;
            for (int z = 1; z < comprimento - 1; z += 3) {
                int ultimo = (largura - 3) / 3;
                for (int i = 0; i <= ultimo; i++) caminho.add(new int[]{1 + 3 * (ida ? i : ultimo - i), z});
                ida = !ida;
            }
            for (int i = 0; i < caminho.size(); i++) {
                int[] c = caminho.get(i);
                bloco(c[0], y, c[1], Material.STONE);
                if (i == caminho.size() - 1) bloco(c[0], y + 1, c[1], Material.HEAVY_WEIGHTED_PRESSURE_PLATE);
                else if (i > 0 && i % 8 == 0) bloco(c[0], y + 1, c[1], Material.LIGHT_WEIGHTED_PRESSURE_PLATE);
            }
            spawn = new Location(w, x0 + 1.5, y + 1, z0 + 1.5);
        } else {
            Material piso = switch (nome) {
                case "tntrun" -> Material.SAND;
                case "spleef" -> Material.SNOW_BLOCK;
                case "roleta" -> Material.WHITE_WOOL;
                default -> Material.STONE;
            };
            for (int x = 0; x < largura; x++)
                for (int z = 0; z < comprimento; z++) {
                    if (nome.equals("tntrun")) bloco(x, y - 1, z, Material.TNT);
                    bloco(x, y, z, piso);
                    if (fechada && (x == 0 || z == 0 || x == largura - 1 || z == comprimento - 1))
                        for (int h = y + 1; h <= y + altura; h++) bloco(x, h, z, nome.equals("lava") ? Material.BARRIER : Material.GLASS);
                }
        }
        gerada = true;
        jogo = nome;
        Bukkit.broadcast(Component.text("Evento " + nome + " aberto! Use /evento entrar"));
    }

    // ---------- menu ----------
    private void botao(Inventory inv, int slot, Material m, String nome) {
        ItemStack item = new ItemStack(m);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(nome));
        item.setItemMeta(meta);
        inv.setItem(slot, item);
    }

    private void menuPrincipal(Player p) {
        Inventory inv = Bukkit.createInventory(new Menu("principal", null), 27, Component.text("Eventos"));
        for (int i = 0; i < JOGOS.size(); i++) botao(inv, 10 + i, ICONES[i], JOGOS.get(i).toUpperCase());
        boolean pvp = getConfig().getBoolean("pvp"), wl = getConfig().getBoolean("whitelist-on");
        botao(inv, 18, pvp ? Material.LIME_DYE : Material.GRAY_DYE, "PvP: " + (pvp ? "ON" : "OFF"));
        botao(inv, 19, wl ? Material.LIME_DYE : Material.GRAY_DYE, "Whitelist: " + (wl ? "ON" : "OFF"));
        botao(inv, 20, Material.NAME_TAG, "Escolher jogadores da whitelist");
        botao(inv, 25, Material.EMERALD_BLOCK, "INICIAR");
        botao(inv, 26, Material.BARRIER, "PARAR");
        p.openInventory(inv);
    }

    private void menuTamanho(Player p, String nome) {
        Inventory inv = Bukkit.createInventory(new Menu("tamanho", nome), 9, Component.text("Tamanho: " + nome));
        for (int i = 0; i < TAMANHOS.length; i++) botao(inv, i, Material.MAP, TAMANHOS[i][0] + "x" + TAMANHOS[i][1]);
        botao(inv, 8, Material.ARROW, "Voltar");
        p.openInventory(inv);
    }

    private void menuWhitelist(Player p) {
        Inventory inv = Bukkit.createInventory(new Menu("wl", null), 54, Component.text("Whitelist"));
        List<String> lista = getConfig().getStringList("whitelist");
        int slot = 0;
        for (Player alvo : Bukkit.getOnlinePlayers()) {
            if (slot == 53) break;
            botao(inv, slot, Material.PLAYER_HEAD, alvo.getName() + (lista.contains(alvo.getName().toLowerCase()) ? " [NA LISTA]" : ""));
            ItemStack cabeca = inv.getItem(slot);
            SkullMeta meta = (SkullMeta) cabeca.getItemMeta();
            meta.setOwningPlayer(alvo);
            cabeca.setItemMeta(meta);
            inv.setItem(slot++, cabeca);
        }
        botao(inv, 53, Material.ARROW, "Voltar");
        p.openInventory(inv);
    }

    @EventHandler
    public void arrastar(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    @EventHandler
    public void clicar(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player p) || !p.hasPermission("evento.admin")) return;
        int s = e.getRawSlot();
        if (s < 0 || s >= e.getView().getTopInventory().getSize() || e.getCurrentItem() == null) return;
        // abrir/fechar menus no próximo tick é mais seguro
        Bukkit.getScheduler().runTask(this, () -> {
            switch (menu.tipo()) {
                case "principal" -> {
                    if (s >= 10 && s < 10 + JOGOS.size()) menuTamanho(p, JOGOS.get(s - 10));
                    else if (s == 18 || s == 19) {
                        String chave = s == 18 ? "pvp" : "whitelist-on";
                        getConfig().set(chave, !getConfig().getBoolean(chave));
                        saveConfig();
                        menuPrincipal(p);
                    } else if (s == 20) menuWhitelist(p);
                    else if (s == 25) {
                        p.closeInventory();
                        if (jogo == null) p.sendMessage("Escolha um jogo e um tamanho primeiro.");
                        else iniciar(p);
                    } else if (s == 26) { p.closeInventory(); encerrar("Evento cancelado."); }
                }
                case "tamanho" -> {
                    if (s == 8) menuPrincipal(p);
                    else if (s < TAMANHOS.length) {
                        p.closeInventory();
                        gerar(p, menu.jogo(), TAMANHOS[s][0], TAMANHOS[s][1]);
                    }
                }
                case "wl" -> {
                    if (s == 53) { menuPrincipal(p); return; }
                    ItemStack item = e.getView().getTopInventory().getItem(s);
                    if (item == null || !(item.getItemMeta() instanceof SkullMeta m) || m.getOwningPlayer() == null) return;
                    String nick = m.getOwningPlayer().getName();
                    if (nick == null) return;
                    List<String> l = getConfig().getStringList("whitelist");
                    if (!l.remove(nick.toLowerCase())) l.add(nick.toLowerCase());
                    getConfig().set("whitelist", l);
                    saveConfig();
                    menuWhitelist(p);
                }
            }
        });
    }

    // ---------- utilidades ----------
    private void avisar(String texto) {
        for (UUID id : vivos) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.showTitle(Title.title(Component.text(texto), Component.empty()));
        }
    }

    private void forPiso(java.util.function.Consumer<Block> acao) {
        for (int x = min.getBlockX(); x <= max.getBlockX(); x++)
            for (int z = min.getBlockZ(); z <= max.getBlockZ(); z++)
                acao.accept(min.getWorld().getBlockAt(x, spawn.getBlockY() - 1, z));
    }

    private void pintarPiso() {
        int desvio = random.nextInt(CORES.length);
        forPiso(b -> {
            int i = (b.getX() - min.getBlockX()) / 3 + 3 * ((b.getZ() - min.getBlockZ()) / 3);
            b.setType(CORES[Math.floorMod(i + desvio, CORES.length)], false);
        });
    }

    private boolean dentro(Block b) {
        return min != null && b.getWorld().equals(min.getWorld())
                && b.getX() >= min.getBlockX() && b.getX() <= max.getBlockX()
                && b.getY() >= min.getBlockY() && b.getY() <= max.getBlockY()
                && b.getZ() >= min.getBlockZ() && b.getZ() <= max.getBlockZ();
    }

    private boolean joga(Player p) { return salvos.containsKey(p.getUniqueId()); }

    // ---------- eventos ----------
    @EventHandler(ignoreCancelled = true)
    public void quebrar(BlockBreakEvent e) {
        if (!joga(e.getPlayer())) {
            if (rodando && dentro(e.getBlock())) e.setCancelled(true);
            return;
        }
        Material m = e.getBlock().getType();
        boolean pode = rodando && dentro(e.getBlock())
                && (jogo.equals("spleef") && m == Material.SNOW_BLOCK || jogo.equals("lava") && m == Material.WHITE_WOOL);
        if (!pode) e.setCancelled(true);
        e.setDropItems(false);
    }

    @EventHandler(ignoreCancelled = true)
    public void colocar(BlockPlaceEvent e) {
        boolean dentro = rodando && dentro(e.getBlock());
        if (!joga(e.getPlayer())) { if (dentro) e.setCancelled(true); return; }
        if (!dentro || !jogo.equals("lava") || (gerada && e.getBlock().getY() > max.getBlockY() - 3)) e.setCancelled(true);
    }

    @EventHandler
    public void escorrer(BlockFromToEvent e) { if (rodando && dentro(e.getBlock())) e.setCancelled(true); }

    @EventHandler(ignoreCancelled = true)
    public void dano(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !joga(p)) return;
        boolean pvp = false;
        if (rodando && (jogo.equals("pvp") || getConfig().getBoolean("pvp")) && e instanceof EntityDamageByEntityEvent ev) {
            var autor = ev.getDamager() instanceof Projectile pr ? pr.getShooter() : ev.getDamager();
            pvp = autor instanceof Player atacante && joga(atacante);
        }
        if (!pvp) { e.setCancelled(true); return; }
        if (e.getFinalDamage() >= p.getHealth()) {
            e.setCancelled(true);
            Bukkit.getScheduler().runTask(this, () -> eliminar(p));
        }
    }

    @EventHandler
    public void fome(FoodLevelChangeEvent e) { if (e.getEntity() instanceof Player p && joga(p) && !(rodando && "lava".equals(jogo))) e.setCancelled(true); }

    @EventHandler
    public void soltar(PlayerDropItemEvent e) { if (joga(e.getPlayer())) e.setCancelled(true); }

    @EventHandler
    public void quit(PlayerQuitEvent e) {
        if (!joga(e.getPlayer())) return;
        sair(e.getPlayer());
        conferirFim();
    }
}
