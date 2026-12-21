package com.example.discordbot.audio;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongFunction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.dv8tion.jda.api.audio.factory.IAudioSendFactory;
import net.dv8tion.jda.api.audio.factory.IAudioSendSystem;
import net.dv8tion.jda.api.audio.factory.IPacketProvider;
import net.dv8tion.jda.api.audio.hooks.ConnectionStatus;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;

public class GuardedAudioSendFactory implements IAudioSendFactory {
    private static final Logger log = LoggerFactory.getLogger(GuardedAudioSendFactory.class);
    public static final int MAX_UDP_PACKET_BYTES = 1450;

    private final IAudioSendFactory delegate;
    private final LongFunction<AudioPlayerSendHandler> handlerLookup;

    public GuardedAudioSendFactory(IAudioSendFactory delegate) {
        this(delegate, guildId -> PlayerManager.getInstance().getSendHandlerIfPresent(guildId));
    }

    public GuardedAudioSendFactory(IAudioSendFactory delegate, LongFunction<AudioPlayerSendHandler> handlerLookup) {
        this.delegate = delegate;
        this.handlerLookup = handlerLookup;
    }

    public IAudioSendFactory getDelegate() {
        return delegate;
    }

    @Override
    public IAudioSendSystem createSendSystem(IPacketProvider packetProvider) {
        GuardedPacketProvider guarded = new GuardedPacketProvider(packetProvider, handlerLookup);
        return delegate.createSendSystem(guarded);
    }

    static final class GuardedPacketProvider implements IPacketProvider {
        private final IPacketProvider delegate;
        private final LongFunction<AudioPlayerSendHandler> handlerLookup;
        private final AtomicBoolean warnedOversized = new AtomicBoolean(false);
        private volatile long cachedGuildId = -1L;

        GuardedPacketProvider(IPacketProvider delegate, LongFunction<AudioPlayerSendHandler> handlerLookup) {
            this.delegate = delegate;
            this.handlerLookup = handlerLookup;
        }

        private AudioPlayerSendHandler resolveHandler() {
            long guildId = cachedGuildId;
            if (guildId < 0L) {
                AudioChannel channel = delegate.getConnectedChannel();
                if (channel != null && channel.getGuild() != null) {
                    guildId = channel.getGuild().getIdLong();
                    cachedGuildId = guildId;
                }
            }
            if (guildId < 0L || handlerLookup == null) {
                return null;
            }
            return handlerLookup.apply(guildId);
        }

        @Override
        public String getIdentifier() {
            return delegate.getIdentifier();
        }

        @Override
        public AudioChannel getConnectedChannel() {
            return delegate.getConnectedChannel();
        }

        @Override
        public DatagramSocket getUdpSocket() {
            return delegate.getUdpSocket();
        }

        @Override
        public InetSocketAddress getSocketAddress() {
            return delegate.getSocketAddress();
        }

        @Override
        public DatagramPacket getNextPacket(boolean changeTalking) {
            AudioPlayerSendHandler handler = resolveHandler();
            long before = handler != null ? handler.getProvidedFrameSeq() : -1L;

            DatagramPacket packet = delegate.getNextPacket(changeTalking);
            if (packet == null) {
                return null;
            }

            if (handler != null && handler.getProvidedFrameSeq() == before) {
                return null;
            }

            int length = packet.getLength();
            if (length <= 0) {
                return null;
            }
            if (length > MAX_UDP_PACKET_BYTES) {
                if (warnedOversized.compareAndSet(false, true)) {
                    log.warn("Dropping oversized UDP audio packet ({} bytes > {}) for {}",
                            length, MAX_UDP_PACKET_BYTES, delegate.getIdentifier());
                }
                return null;
            }
            return packet;
        }

        @Override
        public ByteBuffer getNextPacketRaw(boolean changeTalking) {
            AudioPlayerSendHandler handler = resolveHandler();
            long before = handler != null ? handler.getProvidedFrameSeq() : -1L;

            ByteBuffer packet = delegate.getNextPacketRaw(changeTalking);
            if (packet == null || !packet.hasRemaining()) {
                return null;
            }

            // JDA 6.8.0's PacketProvider returns its internal buffer even when canProvide() is false.
            // Drop those idle/stale frames before udpqueue transmits them.
            if (handler != null && handler.getProvidedFrameSeq() == before) {
                return null;
            }

            int remaining = packet.remaining();
            if (remaining > MAX_UDP_PACKET_BYTES) {
                if (warnedOversized.compareAndSet(false, true)) {
                    log.warn("Dropping oversized raw UDP audio packet ({} bytes > {}) for {}",
                            remaining, MAX_UDP_PACKET_BYTES, delegate.getIdentifier());
                }
                return null;
            }
            return packet;
        }

        @Override
        public void onConnectionError(ConnectionStatus status) {
            log.warn("Audio send system reported connection error for '{}': {}", delegate.getIdentifier(), status);
            delegate.onConnectionError(status);
        }

        @Override
        public void onConnectionLost() {
            log.warn("Audio send system lost UDP route for '{}'.", delegate.getIdentifier());
            delegate.onConnectionLost();
        }
    }
}
