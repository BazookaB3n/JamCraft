package com.retrotechie.MusicJam.Station;

import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * A station message carried through the game server, for servers that have JamCraft installed.
 *
 * <p>This is the second of the two transports, and the optional one. It carries exactly the same
 * JSON as the direct socket transport, so {@link StationCore} cannot tell the difference. Being a
 * single string is the whole point: the protocol can grow without touching a codec.
 *
 * <p>The same payload type is registered in both directions, because the traffic is symmetrical.
 *
 * <p>A vanilla server cannot do this. Its <code>handleCustomPayload</code> is an empty method, so
 * a packet sent to it is discarded rather than forwarded. That is what {@link StationHost} exists
 * for.
 */
public record StationPacket(String json) implements CustomPacketPayload {

	//Spelled out rather than the mod id constant on purpose: MainJam is a client class, and this
	//one has to load on a dedicated server too.
	private static final String NAMESPACE = "jamcraft";

	//Built from a namespace and a path explicitly. CustomPacketPayload.createType looks like the
	//obvious way to do this, but it runs the whole string through Identifier.withDefaultNamespace,
	//which treats it as a *path* and prepends "minecraft:". Passing "jamcraft:station" there makes
	//a path containing a colon, which is not a legal path character, so it throws at load time.
	public static final CustomPacketPayload.Type<StationPacket> TYPE =
			new CustomPacketPayload.Type<>(Identifier.fromNamespaceAndPath(NAMESPACE, "station"));

	public static final StreamCodec<FriendlyByteBuf, StationPacket> CODEC =
			CustomPacketPayload.codec(StationPacket::write, StationPacket::read);

	private void write(FriendlyByteBuf buf) {
		buf.writeUtf(json, StationProtocol.MAX_LINE);
	}

	private static StationPacket read(FriendlyByteBuf buf) {
		//Bounded on the way in as well: the sender is not necessarily friendly.
		return new StationPacket(buf.readUtf(StationProtocol.MAX_LINE));
	}

	@Override
	public CustomPacketPayload.Type<StationPacket> type() {
		return TYPE;
	}

	/** Both ends must register this before a connection is made, whichever way they will send. */
	public static void register() {
		PayloadTypeRegistry.serverboundPlay().register(TYPE, CODEC);
		PayloadTypeRegistry.clientboundPlay().register(TYPE, CODEC);
	}
}
