package folk.sisby.surveyor;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SurveyorSourceGuardTest {
	private static final Path SRC = Path.of(System.getProperty("surveyor.projectDir", "."), "src/main/java/folk/sisby/surveyor");

	private static String read(String file) throws IOException {
		return Files.readString(SRC.resolve(file));
	}

	@Test
	@DisplayName("Region state is only touched under the region's monitor")
	void regionStateGuarded() throws IOException {
		String src = read("terrain/RegionSummary.java");
		for (String sig : new String[]{"boolean contains(ChunkPos", "ChunkSummary get(ChunkPos", "ChunkSummary get(int x", "void set(int x", "BitSet bitSet()", "void putChunk(", "BitSet readUpdatePacket(", "S2CUpdateRegionPacket createUpdatePacket(", "ValueView getBiomePalette()", "ValueView getBlockPalette()", "boolean isLoaded()", "void readNbt("}) {
			int at = src.indexOf(sig);
			assertTrue(at > 0, sig);
			String line = src.substring(src.lastIndexOf('\n', at), at);
			assertTrue(line.contains("synchronized"), sig + " must be synchronized");
		}
		assertTrue(src.contains("synchronized (RegionSummary.this)"), "the write completion must unload under the monitor");
	}

	@Test
	@DisplayName("No save is skipped and every file goes through SafeNbtWriter")
	void savesGoThroughSafeWriter() throws IOException {
		assertFalse(read("terrain/RegionSummary.java").contains("if (saving) return;"), "a running save must not skip the next one");
		try (var files = Files.walk(SRC)) {
			for (Path file : files.filter(p -> p.toString().endsWith(".java") && !p.endsWith("SafeNbtWriter.java")).toList()) {
				String src = Files.readString(file);
				assertFalse(src.contains("NbtIo.writeCompressed"), SRC.relativize(file) + " writes a summary file directly");
				assertFalse(src.contains("Util.ioPool()"), SRC.relativize(file) + " writes on the IO pool without ordering");
			}
		}
		assertTrue(read("ServerSummary.java").contains("if (force) SafeNbtWriter.flush();"), "forced saves must wait for the writes");
	}

	@Test
	@DisplayName("A sent chunk's payload is built only for recipients")
	void addChunkBuildsLazily() throws IOException {
		String src = read("PlayerSummary.java");
		String addChunk = src.substring(src.indexOf("public void addChunk(ResourceKey<Level> dimension, ChunkPos pos, boolean updateClient) {"));
		addChunk = addChunk.substring(0, addChunk.indexOf("SurveyorExploration.super.addChunk"));
		assertTrue(addChunk.indexOf("S2CPacket.hasRecipients(") < addChunk.indexOf("S2CUpdateRegionPacket.of("), "check recipients before building the payload");
		String packet = read("packet/S2CPacket.java");
		String recipients = packet.substring(packet.indexOf("static boolean hasRecipients("));
		recipients = recipients.substring(0, recipients.indexOf("\n\t}"));
		assertFalse(recipients.contains("getSharingPlayers(") || recipients.contains("stream()"), "the per-chunk recipient check must not build player sets");
	}

	@Test
	@DisplayName("A player save reports the real online state")
	void playerSaveKeepsOnlineState() throws IOException {
		String src = read("mixin/MixinServerPlayerEntity.java");
		assertTrue(src.contains("updatePlayer(Surveyor.getUuid(self), nbt, !self.hasDisconnected())"));
	}

	@Test
	@DisplayName("Cross-thread state is concurrent and client events run on the client thread")
	void clientThreadOwnership() throws IOException {
		assertTrue(read("ServerSummary.java").contains("this.worlds = new ConcurrentHashMap<>()"));
		String events = read("client/SurveyorClientEvents.java");
		assertTrue(events.contains("Minecraft.getInstance().execute("), "off-thread invocations must hand off");
		assertTrue(events.contains("bits.clone()") && events.contains("ImmutableMultimap.copyOf("), "arguments must be snapshotted before the hand-off");
	}

	@Test
	@DisplayName("Structure discovery skips unchanged views and allocates no boxes")
	void structureDiscoveryCheap() throws IOException {
		String src = read("structure/WorldStructures.java");
		assertFalse(src.contains("inflatedBy("), "inflatedBy allocates a box per structure and per piece");
		assertTrue(src.contains("serverSummary.viewHit("), "the view raycast must go through the per-player memo");
	}

	@Test
	@DisplayName("Group explorations are live views; entity summaries are reused")
	void noPerCallCopies() throws IOException {
		String server = read("ServerSummary.java");
		String sharing = server.substring(server.indexOf("public SurveyorExploration getSharingExploration("));
		sharing = sharing.substring(0, sharing.indexOf("\n\t}"));
		assertTrue(sharing.contains("new GroupExploration(") && !sharing.contains("ofMerged("), "group explorations must not deep-copy");
		assertFalse(read("client/SurveyorClient.java").contains("ofMerged("), "the client's exploration must be a live union");
		String client = read("client/ClientSummary.java");
		assertTrue(client.contains("entitySummaries.get(player)"), "players() must reuse the entity summary of a player");
	}

	@Test
	@DisplayName("The region unload check scans the whole region and allocates nothing")
	void unloadCheckCoversRegion() throws IOException {
		String src = read("terrain/RegionSummary.java");
		String check = src.substring(src.indexOf("public boolean isUnloaded(Level world) {"));
		check = check.substring(0, check.indexOf("\n\t}"));
		assertFalse(check.contains("toChunks(") || check.contains("stream()"), "runs on every chunk unload: no per-call sets or streams");
		assertTrue(check.contains("RegionPos.CHUNK_SIZE"), "must cover all CHUNK_SIZE × CHUNK_SIZE chunks of the region");
	}

	@Test
	@DisplayName("Client summaries tolerate connections without a summary (ReplayMod)")
	void summariesSkipNulls() throws IOException {
		String src = read("client/SurveyorClient.java");
		String method = src.substring(src.indexOf("public static Map<ResourceKey<Level>, WorldSummary> getSummaries("));
		method = method.substring(0, method.indexOf("\n\t}"));
		assertFalse(method.contains("Collectors.toMap"), "toMap throws on the null summary of a replay connection");
		assertTrue(method.contains("summary != null"));
	}

	@Test
	@DisplayName("A POI in a chunk that is still generating waits for the chunk instead of forcing it to load")
	void worldgenPoisDeferred() throws IOException {
		assertFalse(read("mixin/MixinDebugPackets.java").contains("forBlock("), "the POI hook must not read the world directly");
		String src = read("landmark/PoiLandmarks.java");
		String hook = src.substring(src.indexOf("public static void onPoiAdded("));
		hook = hook.substring(0, hook.indexOf("\n\t}"));
		assertTrue(hook.indexOf("getChunkNow(") >= 0 && hook.indexOf("getChunkNow(") < hook.indexOf("add(world, pos)"), "check the chunk is loaded before building the landmark");
	}

	@Test
	@DisplayName("The mod list's Config button opens NeoForge's config screen")
	void configScreenRegistered() throws IOException {
		assertTrue(read("client/SurveyorClient.java").contains("registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new)"));
	}

	@Test
	@DisplayName("Positions of spectators and invisible players aren't sent")
	void hiddenPlayersNotSent() throws IOException {
		String src = read("ServerSummary.java");
		assertTrue(src.contains("if (!isHidden(player)) onlinePlayers.put(uuid, PlayerSummary.of(player));"), "periodic position updates skip hidden players");
		assertTrue(src.contains("if (online && player != null && isHidden(player)) {") && src.contains("S2CGroupUpdatedPacket.of(uuid, newSummary)"), "save-time updates skip hidden players");
		String update = src.substring(src.indexOf("if (online && player != null && isHidden(player)) {"));
		assertTrue(update.indexOf("return;") < update.indexOf("S2CGroupUpdatedPacket.of("), "return before sending");
	}

	@Test
	@DisplayName("A group change tells map mods their exploration was replaced")
	void groupChangeResetsExploration() throws IOException {
		String src = read("client/SurveyorClientNetworking.java");
		String method = src.substring(src.indexOf("private static void handleGroupChanged("));
		method = method.substring(0, method.indexOf("\n\t}"));
		assertTrue(method.indexOf("replaceTerrain(") < method.indexOf("SurveyorClientEvents.Invoke.explorationReset()"), "fire after the exploration is replaced");
	}

	@Test
	@DisplayName("Known-data packets that leave out a dimension don't kick the player")
	void knownDataToleratesMissingDimensions() throws IOException {
		String src = read("SurveyorNetworking.java");
		assertFalse(src.contains("packet.starts().get(world.dimension()).forEach("), "a dimension missing from the client's structures throws");
		assertFalse(src.contains("packet.landmarks().get(summary.dimension())"), "a dimension missing from the client's landmarks throws");
	}

	@Test
	@DisplayName("Structure placement works with any WorldGenLevel")
	void structurePlacementNoCast() throws IOException {
		assertFalse(read("mixin/MixinStructureStart.java").contains("(WorldGenRegion)"), "other mods' WorldGenLevel wrappers aren't WorldGenRegions");
	}

	@Test
	@DisplayName("Palette views are safe to read while the server thread appends")
	void paletteViewConcurrent() throws IOException {
		assertTrue(read("util/RegistryPalette.java").contains("values = new CopyOnWriteArrayList<>()"), "the client thread reads palette values in singleplayer");
	}

	@Test
	@DisplayName("Positions are only sent when someone in the group moved or turned")
	void positionsOnlyOnChange() throws IOException {
		String src = read("ServerSummary.java");
		assertTrue(src.contains("playerSummary.markPositionSynced()) changed = true;"), "each online player's position is compared with the last one sent");
		assertTrue(src.contains("if (online < 2 || !changed) continue;"), "an unchanged group sends nothing");
		String player = read("PlayerSummary.java");
		assertTrue(player.contains("if (positionSynced && state == syncedPositionState) return false;"));
	}

	@Test
	@DisplayName("POIs from chunks still generating are skipped when poiLandmarksFromWorldgen is off")
	void worldgenPoisOptional() throws IOException {
		String src = read("landmark/PoiLandmarks.java");
		String skip = src.substring(src.indexOf("} else if (!Surveyor.CONFIG.builtins.poiLandmarksFromWorldgen) {"));
		skip = skip.substring(0, skip.indexOf("} else {"));
		assertFalse(skip.contains("byChunk"), "the deferral must honour the option");
	}

	@Test
	@DisplayName("Every field the access transformer opens is read where its class is used")
	void accessTransformerFieldsUsed() throws IOException {
		List<String> sources;
		try (Stream<Path> files = Files.walk(SRC)) {
			sources = files.filter(f -> f.toString().endsWith(".java")).map(f -> {
				try {
					return Files.readString(f).replaceAll("(?m)^(import|package) .*$", "");
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
			}).toList();
		}
		for (String line : Files.readAllLines(SRC.resolve("../../../../resources/META-INF/accesstransformer.cfg").normalize())) {
			String[] parts = line.trim().split(" ");
			if (parts.length != 3 || parts[2].contains("(")) continue;
			String owner = parts[1].substring(parts[1].lastIndexOf('.') + 1).split("\\$")[0];
			Pattern access = Pattern.compile("\\." + parts[2] + "\\b(?!\\s*\\()");
			assertTrue(sources.stream().anyMatch(src -> src.contains(owner) && access.matcher(src).find()), "unused access transformer entry: " + line);
		}
	}
}
