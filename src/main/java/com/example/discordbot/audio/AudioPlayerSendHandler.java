package com.example.discordbot.audio;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.track.playback.MutableAudioFrame;

import net.dv8tion.jda.api.audio.AudioSendHandler;

public class AudioPlayerSendHandler implements AudioSendHandler {
    private static final Logger log = LoggerFactory.getLogger(AudioPlayerSendHandler.class);
    private static final int BUFFER_CAPACITY = 2048;
    public static final int SILENCE_TAIL_FRAMES = 5;
    private static final byte[] OPUS_SILENCE = new byte[] { (byte) 0xF8, (byte) 0xFF, (byte) 0xFE };

    // Adapts LavaPlayer output frames into JDA's voice send interface using a direct buffer
    // so JDA does not have to copy each 20ms frame before DAVE encryption.
    private final AudioPlayer audioPlayer;
    private final ByteBuffer buffer;
    private final ByteBuffer silenceBuffer;
    private final MutableAudioFrame frame;
    private final AtomicLong providedFrameSeq;
    private volatile int silenceFramesRemaining;
    private volatile boolean pendingSilenceFrame;

    public AudioPlayerSendHandler(AudioPlayer audioPlayer) {
        this.audioPlayer = audioPlayer;
        this.buffer = ByteBuffer.allocateDirect(BUFFER_CAPACITY);
        this.silenceBuffer = ByteBuffer.allocateDirect(OPUS_SILENCE.length);
        this.silenceBuffer.put(OPUS_SILENCE).flip();
        this.frame = new MutableAudioFrame();
        this.frame.setBuffer(buffer);
        this.providedFrameSeq = new AtomicLong(0L);
        this.silenceFramesRemaining = 0;
        this.pendingSilenceFrame = false;
    }

    @Override
    public boolean canProvide() {
        boolean provided;
        try {
            provided = audioPlayer.provide(frame);
        } catch (RuntimeException e) {
            log.error("Failed to pull audio frame from player", e);
            pendingSilenceFrame = false;
            return false;
        }

        if (provided) {
            silenceFramesRemaining = SILENCE_TAIL_FRAMES;
            pendingSilenceFrame = false;
            return true;
        }

        if (silenceFramesRemaining > 0) {
            silenceFramesRemaining--;
            pendingSilenceFrame = true;
            return true;
        }

        pendingSilenceFrame = false;
        return false;
    }

    @Override
    public ByteBuffer provide20MsAudio() {
        providedFrameSeq.incrementAndGet();
        if (pendingSilenceFrame) {
            return silenceBuffer.duplicate();
        }
        return buffer.flip();
    }

    @Override
    public boolean isOpus() {
        return true;
    }

    public long getProvidedFrameSeq() {
        return providedFrameSeq.get();
    }

    public void resetSilenceState() {
        silenceFramesRemaining = 0;
        pendingSilenceFrame = false;
    }

    ByteBuffer getBuffer() {
        return buffer;
    }
}
