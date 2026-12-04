package com.github.dsquare68.homeforge.page;

import com.github.dsquare68.homeforge.plugin.PluginManagerService;
import com.github.dsquare68.homeforge.plugin.PluginMetaService;
import com.github.dsquare68.homeforge.plugin.StorePlugin;
import com.github.dsquare68.homeforge.security.Roles;
import com.github.dsquare68.homeforgeapi.spi.HubPlugin;
import com.github.dsquare68.homeforgeapi.spi.PluginMetadata;
import com.github.dsquare68.homeforgeapi.ui.BaseLayout;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;
import com.vaadin.flow.spring.security.AuthenticationContext;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.vaadin.flow.component.html.Image;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.server.StreamResource;

import jakarta.annotation.security.RolesAllowed;

import java.io.ByteArrayInputStream;
import java.util.List;

@RolesAllowed({"USER", "ADMIN"})
@Route(value = "plugins", layout = BaseLayout.class)
public class PluginForge extends VerticalLayout {

    private static final Logger log = LoggerFactory.getLogger(PluginForge.class);

    private final PluginManagerService pluginManagerService;
    private final PluginMetaService pluginMetaService;
    private final boolean admin;

    public PluginForge(PluginManagerService pluginManagerService, PluginMetaService pluginMetaService,
            AuthenticationContext authenticationContext) {
        this.pluginManagerService = pluginManagerService;
        this.pluginMetaService = pluginMetaService;
        this.admin = authenticationContext.hasRole(Roles.ADMIN.name());

        add(new H2("Installed Plugins"));

        List<HubPlugin> plugins = pluginManagerService.getActivePluginInstances();

        if (plugins.isEmpty()) {
            add(new Paragraph("No plugins installed."));
        }
        for (HubPlugin plugin : plugins) {
            add(buildPluginCard(plugin));
        }

        if (admin && pluginMetaService.isStoreMode()) {
            add(new H2("Plugin Store"));
            if (pluginMetaService.isStoreConfigured()) {
                addStore();
            } else {
                add(new Paragraph("Plugin store URL is not configured (hub.plugin-store.url)."));
            }
        }
    }

    private void addStore() {
        List<StorePlugin> available;
        try {
            available = pluginMetaService.availablePlugins();
        } catch (RuntimeException e) {
            log.warn("Could not load plugin store index: {}", e.getMessage(), e);
            add(new Paragraph("Could not reach the plugin store: " + e.getMessage()));
            return;
        }
        if (available.isEmpty()) {
            add(new Paragraph("The plugin store has no plugins."));
        }
        for (StorePlugin plugin : available) {
            add(buildStoreCard(plugin));
        }
    }

    private VerticalLayout buildStoreCard(StorePlugin plugin) {
        VerticalLayout card = card();

        Span name = new Span(plugin.name() != null ? plugin.name() : plugin.id());
        name.getStyle().set("font-weight", "bold").set("font-size", "var(--lumo-font-size-l)");
        HorizontalLayout header = new HorizontalLayout(name, versionLabel(plugin.version()));
        header.setDefaultVerticalComponentAlignment(Alignment.CENTER);
        card.add(header);

        if (plugin.description() != null) {
            Paragraph description = new Paragraph(plugin.description());
            description.getStyle().set("margin", "0");
            card.add(description);
        }

        Button install = new Button("Install");
        install.addThemeVariants(ButtonVariant.PRIMARY);
        if (pluginManagerService.isInstalled(plugin.id())) {
            install.setText("Installed");
            install.setEnabled(false);
        }
        install.setDisableOnClick(true);
        install.addClickListener(e -> {
            try {
                pluginMetaService.installFromStore(plugin.id());
                notify("Installed " + plugin.id(), NotificationVariant.SUCCESS);
                UI.getCurrent().getPage().reload();
            } catch (RuntimeException ex) {
                log.error("Installing '{}' from the store failed", plugin.id(), ex);
                notify("Install failed: " + ex.getMessage(), NotificationVariant.ERROR);
                install.setEnabled(true);
            }
        });
        card.add(install);
        return card;
    }

    private Button removeButton(PluginMetadata meta) {
        Button remove = new Button("Remove");
        remove.addThemeVariants(ButtonVariant.PRIMARY, ButtonVariant.ERROR);
        remove.addClickListener(e -> {
            ConfirmDialog dialog = new ConfirmDialog();
            dialog.setHeader("Remove " + meta.name() + "?");
            dialog.setText("This drops the plugin's database schema (" + meta.schema()
                    + ") and all its data, and deletes the plugin jar.");
            dialog.setCancelable(true);
            dialog.setConfirmText("Remove");
            dialog.setConfirmButtonTheme("error primary");
            dialog.addConfirmListener(event -> {
                try {
                    pluginManagerService.uninstallPlugin(meta.id());
                    notify("Removed " + meta.name(), NotificationVariant.SUCCESS);
                    UI.getCurrent().getPage().reload();
                } catch (RuntimeException ex) {
                    log.error("Removing '{}' failed", meta.id(), ex);
                    notify("Remove failed: " + ex.getMessage(), NotificationVariant.ERROR);
                }
            });
            dialog.open();
        });
        return remove;
    }

    private static void notify(String message, NotificationVariant variant) {
        Notification notification = Notification.show(message, 4000, Notification.Position.TOP_CENTER);
        notification.addThemeVariants(variant);
    }

    private static VerticalLayout card() {
        VerticalLayout card = new VerticalLayout();
        card.getStyle()
                .set("border", "1px solid var(--lumo-contrast-20pct)")
                .set("border-radius", "var(--lumo-border-radius-m)")
                .set("padding", "var(--lumo-space-m)");
        return card;
    }

    private static Span versionLabel(String version) {
        Span label = new Span("v" + version);
        label.getStyle()
                .set("font-size", "var(--lumo-font-size-s)")
                .set("color", "var(--lumo-secondary-text-color)")
                .set("margin-left", "var(--lumo-space-s)");
        return label;
    }

    private VerticalLayout buildPluginCard(HubPlugin plugin) {
        PluginMetadata meta = plugin.getMetadata();

        VerticalLayout card = card();

        // Header row: icon + name + version badge
        HorizontalLayout header = new HorizontalLayout();
        header.setDefaultVerticalComponentAlignment(Alignment.CENTER);

        byte[] iconBytes = plugin.getIconBytes();
        if (iconBytes != null) {
            StreamResource res = new StreamResource("icon", () -> new ByteArrayInputStream(iconBytes));
            Image icon = new Image(res, meta.name());
            icon.setWidth("32px");
            icon.setHeight("32px");
            header.add(icon);
        }

        Span name = new Span(meta.name());
        name.getStyle().set("font-weight", "bold").set("font-size", "var(--lumo-font-size-l)");

        header.add(name, versionLabel(meta.version()));

        // Description
        Paragraph description = new Paragraph(meta.description());
        description.getStyle().set("margin", "0");

        // Path and schema badges
        HorizontalLayout metaRow = new HorizontalLayout();
        metaRow.add(badge("Path: " + meta.path()));
        metaRow.add(badge("Schema: " + meta.schema()));

        HorizontalLayout top = new HorizontalLayout(header);
        top.setWidthFull();
        top.setDefaultVerticalComponentAlignment(Alignment.CENTER);
        Button remove = removeButton(meta);
        top.add(remove);
        top.setFlexGrow(1, header);
        top.setJustifyContentMode(JustifyContentMode.BETWEEN);

        card.add(top, description, metaRow);
        return card;
    }

    private Span badge(String text) {
        Span badge = new Span(text);
        badge.getStyle()
                .set("background", "var(--lumo-contrast-10pct)")
                .set("border-radius", "var(--lumo-border-radius-s)")
                .set("font-size", "var(--lumo-font-size-xs)")
                .set("padding", "2px 6px");
        return badge;
    }
}
