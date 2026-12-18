package com.shop.catalog.config;

import com.shop.catalog.domain.Docs.*;
import com.shop.catalog.domain.repo.*;
import com.shop.catalog.service.ImageStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.GradientPaint;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.List;

/** Approved sample catalogue (CAT001.., PRD001..) owned by SELL001. Idempotent. */
@Component
@Order(2)
public class SampleDataSeeder implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(SampleDataSeeder.class);
    static String cat(int n) { return String.format("00000000-0000-0000-0005-%012d", n); }
    static String prd(int n) { return String.format("00000000-0000-0000-0012-%012d", n); }
    private static final String SELL001 = "00000000-0000-0000-0011-000000000001";
    private static final String ADMIN_USER = "00000000-0000-0000-0000-000000000002";

    private final CategoryRepository categories; private final ProductRepository products; private final VariantRepository variants; private final ImageRepository images;
    private final AttributeRepository attributes; private final OfferRepository offers; private final ImageStorage storage; private final AppProps props;

    public SampleDataSeeder(CategoryRepository categories, ProductRepository products, VariantRepository variants, ImageRepository images, AttributeRepository attributes,
                            OfferRepository offers, ImageStorage storage, AppProps props) {
        this.categories = categories; this.products = products; this.variants = variants; this.images = images; this.attributes = attributes; this.offers = offers; this.storage = storage; this.props = props;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!props.seedEnabled() || categories.existsById(cat(1))) return;
        try {
            category(1, "Electronics", null); category(2, "Mobiles", cat(1)); category(3, "Laptops", cat(1)); category(4, "Fashion", null); category(5, "Home & Kitchen", null);
            attribute(1, cat(1), "Warranty", "ENUM", List.of("6 months", "1 year", "2 years"), false);
            attribute(2, cat(2), "Storage", "ENUM", List.of("64 GB", "128 GB", "256 GB"), true);
            attribute(3, cat(4), "Material", "TEXT", List.of(), false);
            product(1, cat(2), "Nova X Smartphone", "Nova", "6.5 inch AMOLED display, 50 MP camera and a two-day battery. Dual SIM with 5G support.", "PUBLISHED", new Color(33, 150, 243),
                    Map.of("Storage", "128 GB", "Warranty", "1 year"), List.of(new Spec("Display", "6.5\" AMOLED"), new Spec("Battery", "5000 mAh")),
                    List.of(v("NOVA-X-128-BLK", Map.of("Color", "Black", "Storage", "128 GB"), "24999.00"), v("NOVA-X-256-BLU", Map.of("Color", "Blue", "Storage", "256 GB"), "28999.00")));
            product(2, cat(3), "AeroBook Pro 15 Laptop", "AeroBook", "Thin and light 15 inch laptop with 16 GB RAM, 512 GB SSD and an all-day battery for work and study.", "PUBLISHED", new Color(96, 125, 139),
                    Map.of("Warranty", "2 years"), List.of(new Spec("RAM", "16 GB"), new Spec("Storage", "512 GB SSD")),
                    List.of(v("AERO-15-I5", Map.of("Processor", "Core i5"), "58999.00"), v("AERO-15-I7", Map.of("Processor", "Core i7"), "72999.00")));
            product(3, cat(1), "PulseBuds Wireless Earbuds", "Pulse", "True wireless earbuds with active noise cancellation and 30 hours of total playtime with the charging case.", "PUBLISHED", new Color(156, 39, 176),
                    Map.of("Warranty", "6 months"), List.of(new Spec("Battery", "30 h with case")), List.of(v("PULSE-BUDS-WHT", Map.of("Color", "White"), "2499.00")));
            product(4, cat(4), "Classic Cotton T-Shirt", "Urbane", "Soft 100 percent cotton crew-neck t-shirt with a regular fit. Machine washable and colour-fast.", "PUBLISHED", new Color(255, 152, 0),
                    Map.of("Material", "Cotton"), List.of(new Spec("Fit", "Regular")), List.of(v("TSHIRT-M-RED", Map.of("Size", "M", "Color", "Red"), "599.00"), v("TSHIRT-L-RED", Map.of("Size", "L", "Color", "Red"), "599.00")));
            product(5, cat(5), "Steel Cookware Set (5 pcs)", "HomeChef", "Five piece stainless steel cookware set with glass lids. Induction and gas compatible, dishwasher safe.", "PUBLISHED", new Color(121, 85, 72),
                    Map.of(), List.of(new Spec("Pieces", "5")), List.of(v("COOK-SET-5", Map.of("Pieces", "5"), "3499.00")));
            product(6, cat(2), "Nova Lite Smartphone", "Nova", "Affordable 6.1 inch smartphone with a 13 MP camera and a large battery. Waiting for moderator review.", "PENDING_APPROVAL", new Color(0, 150, 136),
                    Map.of("Storage", "64 GB"), List.of(new Spec("Battery", "4500 mAh")), List.of(v("NOVA-LITE-64", Map.of("Color", "Green", "Storage", "64 GB"), "10999.00")));
            log.info("Seeded sample catalogue (5 categories, 6 products)");
        } catch (Exception e) { log.error("Catalogue sample data could not be created: {}", e.getMessage(), e); }
    }

    private record V(String sku, Map<String, String> attrs, String price) {}
    private static V v(String sku, Map<String, String> attrs, String price) { return new V(sku, attrs, price); }

    private void category(int n, String name, String parent) {
        Category c = new Category(); c.setId(cat(n)); c.setName(name); c.setSlug(name.toLowerCase().replace(" & ", "-").replace(' ', '-')); c.setParentId(parent); c.setCreatedAt(Instant.now()); c.setUpdatedAt(c.getCreatedAt()); categories.save(c);
    }

    private void attribute(int n, String cat, String name, String type, List<String> options, boolean required) {
        Attribute a = new Attribute(); a.setId(String.format("00000000-0000-0000-0013-%012d", n)); a.setCategoryId(cat); a.setName(name); a.setValueType(type); a.setOptions(new ArrayList<>(options)); a.setRequired(required); a.setFilterable(true); a.setCreatedAt(Instant.now()); attributes.save(a);
    }

    private static byte[] png(Color c, String label) throws Exception {
        BufferedImage img = new BufferedImage(480, 480, BufferedImage.TYPE_INT_RGB); Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON); g.setPaint(new GradientPaint(0, 0, c.brighter(), 480, 480, c.darker())); g.fillRect(0, 0, 480, 480);
        g.setColor(new Color(255, 255, 255, 220)); g.fillRoundRect(120, 120, 240, 240, 40, 40); g.setColor(c.darker().darker()); g.setFont(new Font("SansSerif", Font.BOLD, 34));
        FontMetrics fm = g.getFontMetrics(); String s = label.length() > 12 ? label.substring(0, 12) : label; g.drawString(s, 240 - fm.stringWidth(s) / 2, 250); g.dispose();
        ByteArrayOutputStream o = new ByteArrayOutputStream(); ImageIO.write(img, "png", o); return o.toByteArray();
    }

    private void product(int n, String category, String title, String brand, String description, String status, Color color, Map<String, String> attrs, List<Spec> specs, List<V> vs) throws Exception {
        Product p = new Product(); p.setId(prd(n)); p.setSellerId(SELL001); p.setCategoryId(category); p.setTitle(title); p.setDescription(description); p.setBrand(brand); p.setStatus(status);
        p.setCreatedAt(Instant.now().minusSeconds(86400L * (10 - n))); p.setUpdatedAt(Instant.now()); p.setSpecifications(specs); p.setAttributes(new LinkedHashMap<>(attrs));
        p.setSeo(new Seo(Normalized(title) + "-" + prd(n).substring(prd(n).length() - 6), title, description.length() > 150 ? description.substring(0, 150) : description));
        p.getHistory().add(new HistoryEntry(null, "DRAFT", "Product created", SELLER_USER, Instant.now().minusSeconds(86000)));
        p.getHistory().add(new HistoryEntry("DRAFT", "PENDING_APPROVAL", "Submitted for approval", SELLER_USER, Instant.now().minusSeconds(80000)));
        if ("PUBLISHED".equals(status)) { p.getHistory().add(new HistoryEntry("PENDING_APPROVAL", "APPROVED", "Approved by moderator", ADMIN_USER, Instant.now().minusSeconds(70000))); p.getHistory().add(new HistoryEntry("APPROVED", "PUBLISHED", "Published by seller", SELLER_USER, Instant.now().minusSeconds(60000))); }
        BigDecimal min = null;
        for (V x : vs) {
            Variant vr = new Variant(); vr.setId(UUID.nameUUIDFromBytes(("variant-" + x.sku()).getBytes()).toString()); vr.setProductId(p.getId()); vr.setSku(x.sku()); vr.setAttributes(new LinkedHashMap<>(x.attrs())); vr.setCreatedAt(Instant.now()); variants.save(vr);
            Offer o = new Offer(); o.setId(UUID.nameUUIDFromBytes(("offer-" + x.sku()).getBytes()).toString()); o.setVariantId(vr.getId()); o.setProductId(p.getId()); o.setSellerId(SELL001); o.setPrice(new BigDecimal(x.price())); o.setCreatedAt(Instant.now()); o.setUpdatedAt(o.getCreatedAt()); offers.save(o);
            if (min == null || o.getPrice().compareTo(min) < 0) min = o.getPrice();
        }
        p.setMinPrice(min); products.save(p);
        String key = "products/" + p.getId() + "/seed"; String type = storage.put(key, png(color, brand));
        Image im = new Image(); im.setId(UUID.nameUUIDFromBytes(("image-" + p.getId()).getBytes()).toString()); im.setProductId(p.getId()); im.setObjectKey(key); im.setPrimary(true); im.setContentType(type); im.setSortOrder(0); im.setCreatedAt(Instant.now()); images.save(im);
    }

    private static final String SELLER_USER = "00000000-0000-0000-0000-000000000003";
    private static String Normalized(String s) { return s.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", ""); }
}
