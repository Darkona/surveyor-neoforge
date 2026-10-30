package folk.sisby.surveyor.gametest;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.DynamicOps;
import folk.sisby.surveyor.Surveyor;
import folk.sisby.surveyor.SurveyorExploration;
import folk.sisby.surveyor.landmark.Landmark;
import folk.sisby.surveyor.landmark.WorldLandmarks;
import folk.sisby.surveyor.landmark.component.LandmarkComponentTypes;
import folk.sisby.surveyor.structure.WorldStructures;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@GameTestHolder(Surveyor.ID)
@PrefixGameTestTemplate(false)
public final class SurveyorGameTests {
	private static final String ROOM = "room";

	private SurveyorGameTests() {
	}

	@GameTest(template = ROOM)
	public static void litPortalBecomesOneLandmark(GameTestHelper helper) {
		for (int x = 1; x <= 4; x++) {
			for (int y = 1; y <= 5; y++) {
				boolean frame = x == 1 || x == 4 || y == 1 || y == 5;
				if (frame) helper.setBlock(x, y, 3, Blocks.OBSIDIAN);
			}
		}
		helper.setBlock(2, 2, 3, Blocks.FIRE);
		BlockPos inside = helper.absolutePos(new BlockPos(2, 2, 3));
		String prefix = "poi/" + PoiTypes.NETHER_PORTAL.location().getPath() + "/";
		helper.succeedWhen(() -> {
			helper.assertBlockPresent(Blocks.NETHER_PORTAL, 2, 2, 3);
			WorldLandmarks landmarks = WorldLandmarks.of(helper.getLevel());
			helper.assertTrue(landmarks != null, "landmarks are enabled on a dedicated server");
			int found = 0;
			for (Map.Entry<ResourceLocation, Landmark> entry : landmarks.asMap(WorldLandmarks.GLOBAL, null).entrySet()) {
				if (!entry.getKey().getPath().startsWith(prefix)) continue;
				BoundingBox box = entry.getValue().get(LandmarkComponentTypes.BOX);
				if (box == null || !box.isInside(inside)) continue;
				found++;
				helper.assertTrue(box.getXSpan() == 2 && box.getYSpan() == 3 && box.getZSpan() == 1, "the landmark covers the 2x3 portal, got " + box);
				helper.assertTrue(entry.getValue().get(LandmarkComponentTypes.NAME) != null, "the landmark is named after the portal block");
			}
			helper.assertTrue(found == 1, "the lit portal has exactly one landmark, found " + found);
		});
	}

	@GameTest(template = ROOM)
	public static void sentChunkIsExplored(GameTestHelper helper) {
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		ChunkPos far = new ChunkPos(4000, 4000);
		SurveyorExploration exploration = SurveyorExploration.of(player);
		helper.assertFalse(exploration.exploredChunk(helper.getLevel().dimension(), far), "a fresh player has not explored a far chunk");
		exploration.addChunk(helper.getLevel().dimension(), far, false);
		helper.assertTrue(exploration.exploredChunk(helper.getLevel().dimension(), far), "a sent chunk is recorded as explored even when it is not loaded");
		helper.getLevel().getServer().getPlayerList().remove(player);
		helper.succeed();
	}

	@GameTest(template = ROOM)
	public static void unregisteredStructureIsSkipped(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Structure stray = unregisteredCopy(level, helper);
		WorldStructures structures = WorldStructures.of(level);
		helper.assertTrue(structures != null, "structures are enabled on a dedicated server");
		BlockPos pos = helper.absolutePos(new BlockPos(3, 1, 3));
		ChunkPos chunkPos = new ChunkPos(pos);
		StructureStart start = new StructureStart(stray, chunkPos, 0, new PiecesContainer(List.of()));
		structures.contains(level, start);
		structures.put(level, start);
		LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
		Map<Structure, LongSet> references = new HashMap<>(chunk.getAllReferences());
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		try {
			chunk.addReferenceForStructure(stray, chunkPos.toLong());
			WorldStructures.checkStructureExploration(level, player, pos);
		} finally {
			chunk.setAllReferences(references);
			level.getServer().getPlayerList().remove(player);
		}
		helper.succeed();
	}

	private static Structure unregisteredCopy(ServerLevel level, GameTestHelper helper) {
		Registry<Structure> registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
		Structure village = registry.getOrThrow(BuiltinStructures.VILLAGE_PLAINS);
		DynamicOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, level.registryAccess());
		Tag encoded = Structure.DIRECT_CODEC.encodeStart(ops, village).getOrThrow();
		Structure copy = Structure.DIRECT_CODEC.parse(ops, encoded).getOrThrow();
		helper.assertTrue(copy != village && registry.getResourceKey(copy).isEmpty(), "the copy is not in the registry");
		return copy;
	}

	@GameTest(template = ROOM)
	public static void colorCommandsEditLandmarksAndWaypoints(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		WorldLandmarks landmarks = WorldLandmarks.of(level);
		helper.assertTrue(landmarks != null, "landmarks are enabled on a dedicated server");
		BlockPos pos = helper.absolutePos(BlockPos.ZERO);
		ResourceLocation landmarkId = Surveyor.id("command_test/landmark");
		ResourceLocation waypointId = Surveyor.id("command_test/waypoint");
		UUID owner = UUID.fromString("00000000-0000-0000-0000-00000000c0de");
		landmarks.put(Landmark.global(landmarkId, b -> b.add(LandmarkComponentTypes.POS, pos)));
		landmarks.put(Landmark.create(owner, waypointId, b -> b.add(LandmarkComponentTypes.POS, pos)));
		String dimension = level.dimension().location().toString();

		run(helper, "landmarks append " + landmarkId + " surveyor:color red");
		assertColor(helper, landmarks.get(WorldLandmarks.GLOBAL, landmarkId), 0xFF5555);
		run(helper, "landmarks append " + landmarkId + " " + dimension + " surveyor:color #00FF00");
		assertColor(helper, landmarks.get(WorldLandmarks.GLOBAL, landmarkId), 0x00FF00);
		run(helper, "landmarks trim " + landmarkId + " surveyor:color");
		helper.assertTrue(landmarks.get(WorldLandmarks.GLOBAL, landmarkId).get(LandmarkComponentTypes.COLOR) == null, "trim removes the colour");
		run(helper, "landmarks append " + landmarkId + " surveyor:color blue");
		run(helper, "landmarks trim " + landmarkId + " surveyor:color " + dimension);
		helper.assertTrue(landmarks.get(WorldLandmarks.GLOBAL, landmarkId).get(LandmarkComponentTypes.COLOR) == null, "trim with a dimension removes the colour");

		run(helper, "waypoints append " + waypointId + " " + dimension + " " + owner + " surveyor:color #123456");
		assertColor(helper, landmarks.get(owner, waypointId), 0x123456);
		run(helper, "waypoints trim " + waypointId + " surveyor:color " + dimension + " " + owner);
		helper.assertTrue(landmarks.get(owner, waypointId).get(LandmarkComponentTypes.COLOR) == null, "waypoint trim removes the colour");
		helper.succeed();
	}

	private static void run(GameTestHelper helper, String command) {
		MinecraftServer server = helper.getLevel().getServer();
		int result;
		try {
			result = server.getCommands().getDispatcher().execute(command, server.createCommandSourceStack().withSuppressedOutput());
		} catch (CommandSyntaxException | RuntimeException e) {
			throw new GameTestAssertException("/" + command + " failed: " + e);
		}
		helper.assertTrue(result == 1, "/" + command + " returned " + result);
	}

	private static void assertColor(GameTestHelper helper, Landmark landmark, int expected) {
		Integer color = landmark.get(LandmarkComponentTypes.COLOR);
		helper.assertTrue(color != null && (color & 0xFFFFFF) == expected, "colour is " + color + ", expected " + Integer.toHexString(expected));
	}
}
