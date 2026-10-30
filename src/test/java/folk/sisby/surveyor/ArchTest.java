package folk.sisby.surveyor;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ArchTest {
	private static final String MOD = "folk.sisby.surveyor";
	private static final JavaClasses CLASSES = new ClassFileImporter().importPath(Path.of(System.getProperty("surveyor.classes")));
	private static final Map<String, String> COMMON_TO_CLIENT = Map.of(
		MOD + ".WorldSummary", "upstream's design: of() and world() read the client summary only behind isClientSide or a null server",
		MOD + ".SurveyorExploration", "upstream's design: the client's exploration fires SurveyorClientEvents, only reached on the client",
		MOD + ".landmark.WorldLandmarks", "upstream's design: the Xaero's migration reads the client's save path, only reached on the client"
	);
	private static final DescribedPredicate<JavaClass> CLIENT = new DescribedPredicate<>("client code") {
		@Override
		public boolean test(JavaClass type) {
			String name = type.getPackageName();
			return name.startsWith("net.minecraft.client") || name.startsWith("net.neoforged.neoforge.client") || name.startsWith(MOD + ".client") || name.startsWith(MOD + ".mixin.client");
		}
	};
	private static final DescribedPredicate<JavaClass> LISTED_CLIENT_REFERENCE = new DescribedPredicate<>("listed in COMMON_TO_CLIENT") {
		@Override
		public boolean test(JavaClass type) {
			String name = type.getName();
			int nested = name.indexOf('$');
			return COMMON_TO_CLIENT.containsKey(nested < 0 ? name : name.substring(0, nested));
		}
	};
	private static final DescribedPredicate<JavaClass> PLATFORM = new DescribedPredicate<>("the platform or the mod") {
		private static final String[] PACKAGES = {"java.", "javax.", "jdk.", "net.minecraft.", "com.mojang.", "net.neoforged.", "it.unimi.dsi.fastutil.", "org.jetbrains.annotations.", "org.slf4j.", "com.google.", "io.netty.", "org.apache.commons.", "org.joml.", MOD + "."};

		@Override
		public boolean test(JavaClass type) {
			String name = type.getName();
			for (String prefix : PACKAGES) {
				if (name.startsWith(prefix)) return true;
			}
			return type.isPrimitive() || type.isArray() && test(type.getBaseComponentType());
		}
	};

	@Test
	void payloadsLiveInPacket() {
		classes().that().areAssignableTo("net.minecraft.network.protocol.common.custom.CustomPacketPayload")
			.or().areAssignableTo("net.neoforged.neoforge.network.configuration.ICustomConfigurationTask")
			.should().resideInAPackage(MOD + ".packet")
			.check(CLASSES);
	}

	@Test
	void configSpecsLiveInConfig() {
		noClasses().that().resideOutsideOfPackage(MOD + ".config..")
			.should().dependOnClassesThat().haveNameMatching("net\\.neoforged\\.neoforge\\.common\\.ModConfigSpec(\\$.*)?")
			.check(CLASSES);
	}

	@Test
	void mixinPackagesHoldOnlyMixins() {
		classes().that().resideInAPackage(MOD + ".mixin..").and().areTopLevelClasses()
			.should().beAnnotatedWith("org.spongepowered.asm.mixin.Mixin")
			.check(CLASSES);
	}

	@Test
	void everyMixinIsListed() throws IOException {
		JsonObject config = JsonParser.parseString(Files.readString(Path.of(System.getProperty("surveyor.projectDir"), "src/main/resources/surveyor.mixins.json"))).getAsJsonObject();
		String prefix = config.get("package").getAsString() + ".";
		Set<String> listed = new TreeSet<>();
		for (String side : new String[]{"mixins", "client", "server"}) {
			if (!config.has(side)) continue;
			for (JsonElement entry : config.getAsJsonArray(side)) listed.add(prefix + entry.getAsString());
		}
		Set<String> mixins = new TreeSet<>();
		for (JavaClass type : CLASSES) {
			if (type.isAnnotatedWith("org.spongepowered.asm.mixin.Mixin")) mixins.add(type.getName());
		}
		assertEquals(mixins, listed);
	}

	@Test
	void mixinsAreNamedAfterTheirMojmapTarget() {
		for (JavaClass type : CLASSES) {
			if (!type.isAnnotatedWith("org.spongepowered.asm.mixin.Mixin")) continue;
			JavaClass[] targets = (JavaClass[]) type.getAnnotationOfType("org.spongepowered.asm.mixin.Mixin").get("value").orElseThrow();
			assertEquals("Mixin" + targets[0].getSimpleName(), type.getSimpleName(), "mixin named after a target that is not its own");
		}
	}

	@Test
	void commonCodeDoesNotNameClientCode() {
		noClasses().that(not(CLIENT)).and(not(LISTED_CLIENT_REFERENCE))
			.should().dependOnClassesThat(CLIENT)
			.because("a dedicated server must never load client classes; the exceptions are listed with their reason in COMMON_TO_CLIENT")
			.check(CLASSES);
	}

	@Test
	void onlyMixinsNameOtherMods() {
		classes().that().resideOutsideOfPackage(MOD + ".mixin..")
			.should().onlyDependOnClassesThat(PLATFORM)
			.check(CLASSES);
	}
}
