package com.shop.customer.config;

import com.shop.customer.domain.Entities.*;
import com.shop.customer.domain.repo.*;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.UUID;

/** Sample customers USER004 (Rahul) and USER005 (Priya) with addresses and a wishlist. Idempotent. */
@Component
public class SampleDataSeeder implements ApplicationRunner {
    private final ProfileRepository profiles; private final AddressRepository addresses; private final WishlistRepository wishlist; private final AppProps props;
    public SampleDataSeeder(ProfileRepository profiles, AddressRepository addresses, WishlistRepository wishlist, AppProps props) { this.profiles = profiles; this.addresses = addresses; this.wishlist = wishlist; this.props = props; }

    @Override
    public void run(ApplicationArguments args) {
        if (!props.seedEnabled() || profiles.count() > 0) return;
        customer(1, 4, "Rahul Kumar", "+919800000004", "Home", "12 MG Road", "Bengaluru", "Karnataka", "560001", new String[]{"00000000-0000-0000-0012-000000000001"});
        customer(2, 5, "Priya Nair", "+919800000005", "Home", "7 Marine Drive", "Mumbai", "Maharashtra", "400020", new String[]{"00000000-0000-0000-0012-000000000004"});
    }

    private void customer(int n, int userNo, String name, String phone, String label, String line1, String city, String state, String pin, String[] wish) {
        Profile p = new Profile(); p.setId(UUID.fromString(String.format("00000000-0000-0000-0014-%012d", n))); p.setUserId(UUID.fromString(String.format("00000000-0000-0000-0000-%012d", userNo))); p.setFullName(name); p.setPhone(phone); profiles.save(p);
        Address a = new Address(); a.setId(UUID.randomUUID()); a.setCustomerId(p.getId()); a.setLabel(label); a.setRecipientName(name); a.setPhone(phone); a.setLine1(line1); a.setCity(city); a.setState(state); a.setPostalCode(pin); a.setDefaultAddress(true); addresses.save(a);
        for (String w : wish) { WishlistItem i = new WishlistItem(); i.setId(UUID.randomUUID()); i.setCustomerId(p.getId()); i.setProductId(w); wishlist.save(i); }
    }
}
