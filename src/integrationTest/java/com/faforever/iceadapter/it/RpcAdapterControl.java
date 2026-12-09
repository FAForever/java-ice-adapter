package com.faforever.iceadapter.it;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;

/** {@link AdapterControl} over the adapter's JSON-RPC interface, and the decoding of its notifications. */
final class RpcAdapterControl implements AdapterControl {

    private final RpcClient rpc;

    RpcAdapterControl(RpcClient rpc) {
        this.rpc = rpc;
    }

    @Override
    public void hostGame(String map) throws Exception {
        rpc.call("hostGame", map);
    }

    @Override
    public void joinGame(String hostLogin, int hostId) throws Exception {
        rpc.call("joinGame", hostLogin, hostId);
    }

    @Override
    public void connectToPeer(String remoteLogin, int remoteId, boolean offer) throws Exception {
        rpc.call("connectToPeer", remoteLogin, remoteId, offer);
    }

    @Override
    public void disconnectFromPeer(int remoteId) throws Exception {
        rpc.call("disconnectFromPeer", remoteId);
    }

    @Override
    public void sendToGame(GpgNetMessage message) throws Exception {
        // As the client's IceAdapterApi sends it: the header, then the chunks as one list.
        rpc.call("sendToGpgNet", message.header(), message.args());
    }

    @Override
    public JsonNode status() throws Exception {
        return rpc.status();
    }

    /** The event an adapter notification stands for. */
    static AdapterEvent decode(RpcClient.Notification notification) {
        JsonNode params = notification.params();
        return switch (notification.method()) {
            // params: state ("Connected" or "Disconnected")
            case "onConnectionStateChanged" ->
                new AdapterEvent.GameConnection(params.get(0).asText().equals("Connected"));
            // params: localPlayerId, remotePlayerId, connected
            case "onConnected" ->
                new AdapterEvent.PeerConnected(
                        params.get(1).asInt(), params.get(2).asBoolean());
            // params: header, chunks
            case "onGpgNetMessageReceived" -> {
                List<String> args = new ArrayList<>();
                params.path(1).forEach(chunk -> args.add(chunk.asText()));
                yield new AdapterEvent.FromGame(
                        GpgNetMessage.decode(params.get(0).asText(), args));
            }
            // params: localPlayerId, remotePlayerId, msg
            case "onIceMsg" ->
                new AdapterEvent.IceMessage(
                        params.get(1).asInt(),
                        // The jar sends the message as a JSON string, juice-ice-adapter as the object itself.
                        params.get(2).isTextual()
                                ? params.get(2).asText()
                                : params.get(2).toString());
            default -> new AdapterEvent.Other(notification.method(), params);
        };
    }
}
