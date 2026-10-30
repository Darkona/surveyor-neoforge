package folk.sisby.surveyor;

import folk.sisby.surveyor.config.NetworkMode;
import folk.sisby.surveyor.config.SurveyorConfig;
import folk.sisby.surveyor.landmark.WorldLandmarks;
import folk.sisby.surveyor.landmark.component.LandmarkComponentTypes;
import folk.sisby.surveyor.structure.WorldStructures;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.util.UUID;

@Mod(Surveyor.ID)
public class Surveyor {
	public static final String ID = "surveyor";
	public static final Logger LOGGER = LoggerFactory.getLogger(ID);
	public static final String DATA_SUBFOLDER = "data";
	public static final SurveyorConfig CONFIG = new SurveyorConfig();

	public static ResourceLocation id(String path) {
		return ResourceLocation.fromNamespaceAndPath(ID, path);
	}

	public static File getSavePath(ResourceKey<Level> dimension, MinecraftServer server) {
		return DimensionType.getStorageFolder(dimension, server.getWorldPath(LevelResource.ROOT)).resolve(DATA_SUBFOLDER).resolve(Surveyor.ID).toFile();
	}

	@Deprecated(forRemoval = true)
	public static void checkStructureExploration(ServerLevel world, ServerPlayer player, BlockPos pos) {
		WorldStructures.checkStructureExploration(world, player, pos);
	}

	public static boolean canModify(UUID landmarkOwner, @Nullable ServerPlayer player) {
		return player == null || player.hasPermissions(2) || landmarkOwner.equals(Surveyor.getUuid(player)) || !landmarkOwner.equals(WorldLandmarks.GLOBAL) && (Surveyor.CONFIG.networking.waypoints.atLeast(NetworkMode.SERVER) || (Surveyor.CONFIG.networking.waypoints.atLeast(NetworkMode.GROUP) && ServerSummary.of(player.getServer()).getGroup(Surveyor.getUuid(player)).contains(landmarkOwner)));
	}

	public static UUID getUuid(ServerPlayer player) {
		return player.getServer() != null && player.getServer().isSingleplayerOwner(player.getGameProfile()) ? ServerSummary.HOST : player.getUUID();
	}

	public static ServerPlayer getPlayer(MinecraftServer server, UUID uuid) {
		return server.getPlayerList().getPlayer(uuid == ServerSummary.HOST && server.getSingleplayerProfile() != null ? server.getSingleplayerProfile().getId() : uuid);
	}

	static SurveyorExploration explorationForMode(NetworkMode mode, ServerPlayer player) {
		return mode.atLeast(NetworkMode.SERVER) ? null : mode.atLeast(NetworkMode.GROUP) ? SurveyorExploration.ofShared(player) : mode.atLeast(NetworkMode.SOLO) ? SurveyorExploration.of(player) : PlayerSummary.OfflinePlayerSummary.OfflinePlayerExploration.empty(player.getUUID());
	}

	public Surveyor(IEventBus modBus, ModContainer container) {
		container.registerConfig(ModConfig.Type.COMMON, SurveyorConfig.SPEC, "surveyor.toml");
		modBus.addListener(ModConfigEvent.Loading.class, e -> onConfig(e.getConfig()));
		modBus.addListener(ModConfigEvent.Reloading.class, e -> onConfig(e.getConfig()));
		modBus.addListener(SurveyorNetworking::register);
		modBus.addListener(SurveyorNetworking::registerTasks);
		LandmarkComponentTypes.touch();
		SurveyorGameEvents.register();
		LOGGER.info("[Surveyor] is not a map mod");
	}

	private static void onConfig(ModConfig config) {
		if (config.getSpec() == SurveyorConfig.SPEC) CONFIG.bake();
	}
}
