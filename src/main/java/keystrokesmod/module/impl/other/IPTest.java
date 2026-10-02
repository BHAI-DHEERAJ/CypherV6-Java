package keystrokesmod.module.impl.other;

import keystrokesmod.Client;
import keystrokesmod.module.Module;
import keystrokesmod.module.ModuleManager;
import keystrokesmod.module.setting.impl.ButtonSetting;
import keystrokesmod.module.setting.impl.DescriptionSetting;
import keystrokesmod.module.setting.impl.ModeSetting;
import keystrokesmod.utility.Utils;
import keystrokesmod.utility.socks.Socks5Proxy;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class IPTest extends Module {
    private static final String OFF = "Off";
    private static final String RANDOM = "Random";
    private static final int MODE_OFF = 0;
    private static final int MODE_RANDOM = 1;

    private final List<Socks5Proxy> proxies = Collections.synchronizedList(new ArrayList<>());
    private final File file;
    private final ModeSetting proxy;
    private final ButtonSetting shuffle;
    private volatile @Nullable Socks5Proxy active;

    public IPTest() {
        super("IPTest", category.other, "Routes the Minecraft connection through a SOCKS5 proxy, so servers see the proxy IP instead of yours.");
        this.file = new File(Client.mc.mcDataDir + File.separator + "keystrokes", "proxies.txt");
        this.proxy = new ModeSetting("Proxy", new String[]{OFF, RANDOM}, MODE_OFF, "Off disables proxying, Random picks a different proxy for every connection.");
        this.shuffle = new ButtonSetting("New IP", this::randomize);
        this.registerSetting(new DescriptionSetting("Add proxies with .proxy add <host:port[:user:pass]>."));
        this.registerSetting(this.proxy, this.shuffle);
        this.load();
    }

    public static @Nullable Socks5Proxy resolveProxy(@Nullable InetAddress address, int port) {
        IPTest module = ModuleManager.ipTest;
        if (module == null || address == null || !module.isEnabled() || module.proxies.isEmpty()) {
            return null;
        }

        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return null;
        }

        Socks5Proxy selected = module.select();
        if (selected != null) {
            module.active = selected;
        }

        return selected;
    }

    private @Nullable Socks5Proxy select() {
        int mode = (int) this.proxy.getInput();
        if (mode == MODE_OFF) {
            return null;
        }

        if (mode == MODE_RANDOM) {
            if (this.proxies.size() == 1) {
                return this.proxies.get(0);
            }

            Socks5Proxy candidate;
            do {
                candidate = this.proxies.get(Utils.getRandom().nextInt(this.proxies.size()));
            } while (candidate == this.active);

            return candidate;
        }

        int index = mode - MODE_RANDOM - 1;
        return index >= 0 && index < this.proxies.size() ? this.proxies.get(index) : null;
    }

    private void randomize() {
        if (this.proxies.isEmpty()) {
            Utils.sendMessage("&cNo proxies added. Use &7.proxy add &chost:port&c.");
            return;
        }

        Socks5Proxy selected = select();
        if (selected == null) {
            selected = this.proxies.get(Utils.getRandom().nextInt(this.proxies.size()));
        }

        this.active = selected;
        this.proxy.setValue(this.proxies.indexOf(selected) + MODE_RANDOM + 1);
        Utils.sendMessage("&7Next connection will use &b" + selected + "&7.");
    }

    public boolean addProxy(String input) {
        Socks5Proxy parsed = Socks5Proxy.parse(input);
        if (parsed == null) {
            return false;
        }

        for (Socks5Proxy proxy : this.proxies) {
            if (proxy.toString().equals(parsed.toString())) {
                return false;
            }
        }

        this.proxies.add(parsed);
        this.refresh();
        this.save();
        return true;
    }

    public boolean removeProxy(String input) {
        Socks5Proxy parsed = Socks5Proxy.parse(input);
        if (parsed == null) {
            return false;
        }

        boolean removed = this.proxies.removeIf(proxy -> proxy.toString().equals(parsed.toString()));
        if (removed) {
            this.active = null;
            this.refresh();
            this.save();
        }

        return removed;
    }

    public void clearProxies() {
        this.proxies.clear();
        this.active = null;
        this.refresh();
        this.save();
    }

    public @NotNull List<Socks5Proxy> getProxies() {
        synchronized (this.proxies) {
            return new ArrayList<>(this.proxies);
        }
    }

    private void refresh() {
        List<Socks5Proxy> snapshot = getProxies();
        String[] options = new String[snapshot.size() + MODE_RANDOM + 1];
        options[MODE_OFF] = OFF;
        options[MODE_RANDOM] = RANDOM;
        for (int i = 0; i < snapshot.size(); i++) {
            options[i + MODE_RANDOM + 1] = snapshot.get(i).toString();
        }

        int selected = (int) this.proxy.getInput();
        this.proxy.setOptions(options);
        this.proxy.setValue(Math.max(MODE_OFF, Math.min(selected, options.length - 1)));
    }

    private void load() {
        if (!this.file.exists()) {
            this.refresh();
            return;
        }

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(this.file), "UTF-8"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                Socks5Proxy parsed = Socks5Proxy.parse(line);
                if (parsed != null) {
                    this.proxies.add(parsed);
                }
            }
        } catch (Throwable t) {
            Utils.handleException(t, "load proxies");
        }

        this.refresh();
    }

    private void save() {
        File parent = this.file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return;
        }

        try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(this.file), "UTF-8"))) {
            for (Socks5Proxy proxy : getProxies()) {
                String password = proxy.getPassword();
                writer.write(proxy.getHost() + ":" + proxy.getPort()
                        + (proxy.getUsername() == null ? "" : ":" + proxy.getUsername())
                        + (password == null ? "" : ":" + password));
                writer.newLine();
            }
        } catch (IOException e) {
            Utils.handleException(e, "save proxies");
        }
    }

    @Override
    public void onEnable() {
        this.refresh();

        if (this.proxies.isEmpty()) {
            Utils.sendMessage("&cNo proxies. Use &7.proxy add &chost:port&c.");
        } else {
            Utils.sendMessage("&7Proxied connections: &b" + this.proxies.size());
        }
    }

    @Override
    public void onDisable() {
        this.active = null;
    }

    @Override
    public String getInfo() {
        Socks5Proxy current = this.active;
        return current == null ? OFF : current.toString();
    }
}
