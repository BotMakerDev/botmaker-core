// SPDX-FileCopyrightText: 2026 LiQiyeDev
// SPDX-License-Identifier: PolyForm-Noncommercial-1.0.0

package com.botmaker.core.server;

import com.botmaker.bot.params.Param;
import com.botmaker.core.pilot.PhoneParameter;
import com.botmaker.core.pilot.PhoneParameter.Control;
import com.botmaker.core.pilot.PilotBots;
import com.botmaker.core.pilot.picker.PickerMessage.Page;
import com.botmaker.core.pilot.picker.PickerMessage.Picture;
import com.botmaker.core.pilot.picker.PickerMessage.ToPhone;
import com.botmaker.core.pilot.picker.Pickers;
import com.botmaker.core.pilot.picker.TestPickers;
import com.botmaker.core.project.ProjectManager;
import com.botmaker.core.run.variant.Variants;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A phone reads and sets the parameters of a bot of this PC that is not open, and starts it. */
class PhoneBotsTest {

    @TempDir
    Path root;

    private Path farmer;
    private PhoneBots bots;
    private Pickers open;
    private Variants.Libraries libraries;
    private final List<Path> started = new ArrayList<>();

    @BeforeEach
    void aBotOnThisPc() throws IOException {
        farmer = root.resolve("projects/Farmer").toAbsolutePath().normalize();
        // Its values live under this PC's config by its coordinate, which outlives a test: one of its own each time.
        write("pom.xml", """
                <project><modelVersion>4.0.0</modelVersion><groupId>com.me</groupId>\
                <artifactId>farmer-%s</artifactId><version>1.0</version></project>
                """.formatted(UUID.randomUUID()));
        write("src/main/java/com/me/Farmer.java", """
                package com.me;
                public class Farmer {
                    public static void main(String[] args) { }
                }
                """);
        write("src/main/java/com/me/params/bot/Own.java", """
                package com.me.params.bot;

                import com.botmaker.bot.params.Param;
                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;

                @Param.Marker
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Own {
                    Id value();

                    enum Id { ROUNDS, PACE, KEY, PLACES, KEYS }
                }
                """);
        write("src/main/java/com/me/params/bot/Pace.java", """
                package com.me.params.bot;
                public enum Pace { FAST, SLOW }
                """);
        write("src/main/java/com/me/params/bot/Farming.java", """
                package com.me.params.bot;

                import com.botmaker.bot.params.Param;
                import com.botmaker.bot.secrets.Secret;
                import java.util.List;

                @Param
                public class Farming {
                    @Own(Own.Id.ROUNDS)
                    @Param.Shown(description = "How many rounds a run plays.")
                    public int rounds() { return 3; }

                    @Own(Own.Id.PACE)
                    public Pace pace() { return Pace.FAST; }

                    @Own(Own.Id.KEY)
                    public Secret key() { return Secret.of("mail-key"); }

                    @Own(Own.Id.PLACES)
                    public List<String> places() { return List.of("north"); }

                    @Own(Own.Id.KEYS)
                    public List<Secret> keys() { return List.of(Secret.of("bank-key")); }
                }
                """);
        String api = Path.of(Param.class.getProtectionDomain().getCodeSource().getLocation().getPath()).toString();
        libraries = dir -> List.of(api);
        // A core's tests offer no program that draws.
        bots = with(new Pickers(libraries));
    }

    private PhoneBots with(Pickers pickers) {
        open = pickers;
        return new PhoneBots(new ProjectManager(root.resolve("projects"), root.resolve("archive")), List::of, dir -> {
            started.add(dir);
            return "run-1";
        }, libraries, pickers);
    }

    @AfterEach
    void close() {
        open.close();
    }

    @Test
    void theBotsAreThoseOfThisPc() {
        assertEquals(List.of("Farmer"), bots.bots().stream().map(bot -> bot.name()).toList());
        assertEquals("run-1", bots.start(id()));
        assertEquals(List.of(farmer), started);
    }

    @Test
    void aFolderThatIsNotListedIsNoBot() {
        String elsewhere = root.toString();
        assertThrows(IllegalArgumentException.class, () -> bots.params(elsewhere));
        assertThrows(IllegalArgumentException.class, () -> bots.start(elsewhere));
        assertTrue(started.isEmpty());
    }

    @Test
    void eachParameterIsShownByItsType() {
        List<PhoneParameter> params = bots.params(id());
        assertEquals(List.of(Control.WHOLE, Control.CHOICE, Control.SECRET, Control.PC_ONLY, Control.PC_ONLY),
                params.stream().map(PhoneParameter::control).toList());
        PhoneParameter rounds = params.getFirst();
        assertEquals("Farming", rounds.group());
        assertEquals("How many rounds a run plays.", rounds.description());
        assertEquals(Optional.of("3"), rounds.typed());
        assertFalse(rounds.changed());
        assertEquals(List.of("FAST", "SLOW"), params.get(1).choices());
        assertEquals(Optional.of("FAST"), params.get(1).typed());
        assertFalse(params.get(2).toString().contains("mail-key"), "a secret's name stays here");
        assertEquals("List.of(\"north\")", params.get(3).java());
        assertEquals(Optional.of("north"), params.get(3).words());
        assertEquals(Optional.empty(), rounds.words(), "its text says it");
        assertFalse(params.get(4).toString().contains("bank-key"));
        assertEquals(Optional.empty(), params.get(4).words());
    }

    @Test
    void whereItsEditorCanBeShownAListIsPickedAndASecretStaysHere() throws Exception {
        PhoneBots drawing = with(TestPickers.fake(libraries));
        assertEquals(List.of(Control.WHOLE, Control.CHOICE, Control.SECRET, Control.PICKER, Control.PC_ONLY),
                drawing.params(id()).stream().map(PhoneParameter::control).toList());

        BlockingQueue<ToPhone> told = new LinkedBlockingQueue<>();
        Page page = new Page(360, 640, 2, false);
        drawing.openPicker("phone", id(), key("places"), page, told::add);
        assertInstanceOf(Picture.class, told.poll(20, TimeUnit.SECONDS));

        for (String refused : List.of(key("key"), key("keys"), key("rounds"), "com.me:other#X")) {
            assertThrows(IllegalArgumentException.class,
                    () -> drawing.openPicker("phone", id(), refused, page, told::add), refused);
        }
        assertEquals(PilotBots.GONE, assertThrows(IllegalArgumentException.class,
                () -> drawing.openPicker("phone", root.toString(), key("places"), page, told::add)).getMessage());
        assertTrue(told.isEmpty());
    }

    @Test
    void aSetValueIsKeptForThisPcAndTheBotsOwnCodeIsLeftAlone() throws IOException {
        Path source = farmer.resolve("src/main/java/com/me/params/bot/Farming.java");
        String before = Files.readString(source);
        String rounds = key("rounds");

        PhoneParameter set = bots.set(id(), rounds, Optional.of("7")).getFirst();
        assertEquals(Optional.of("7"), set.typed());
        assertTrue(set.changed());
        assertEquals(Optional.of("SLOW"), bots.set(id(), key("pace"), Optional.of("SLOW")).get(1).typed());
        assertEquals(Optional.of("7"), bots.params(id()).getFirst().typed(), "read again from this PC");
        assertEquals(before, Files.readString(source));

        PhoneParameter back = bots.set(id(), rounds, Optional.empty()).getFirst();
        assertEquals(Optional.of("3"), back.typed());
        assertFalse(back.changed());
    }

    @Test
    void whatIsNoValueOfTheTypeIsRefusedAndChangesNothing() {
        String rounds = key("rounds");
        assertThrows(IllegalArgumentException.class, () -> bots.set(id(), rounds, Optional.of("many")));
        assertThrows(IllegalArgumentException.class, () -> bots.set(id(), key("key"), Optional.of("x")));
        assertThrows(IllegalArgumentException.class, () -> bots.set(id(), "com.me:other#X", Optional.of("1")));
        assertTrue(bots.params(id()).stream().noneMatch(PhoneParameter::changed));
    }

    private String id() {
        return bots.bots().getFirst().id();
    }

    private String key(String name) {
        return bots.params(id()).stream().filter(each -> each.name().equals(name)).findFirst().orElseThrow().key()
                .toString();
    }

    private void write(String file, String text) throws IOException {
        Path path = farmer.resolve(file);
        Files.createDirectories(path.getParent());
        Files.writeString(path, text);
    }
}
