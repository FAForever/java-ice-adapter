package com.faforever.iceadapter.util;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.ServerSocket;
import java.net.SocketException;
import java.util.Random;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class NetworkToolbox {

    private static final Random random = new Random();

    /**
     * Returns a free TCP port by generating random ports within the specified range and opening/closing a socket on them
     * @param min Minimum port, inclusive
     * @param max Maximum port, exclusive
     * @return the discovered port
     * @throws NoFreePortException if no port could be found
     */
    public static int findFreeTCPPort(int min, int max) {

        for (int i = 0; i < 10000; i++) {
            int possiblePort = min + random.nextInt(max - min);
            try {
                ServerSocket serverSocket = new ServerSocket(possiblePort);
                serverSocket.close();
                return possiblePort;
            } catch (IOException e) {
                log.trace("TCP port {} could not be used", i, e);
            }
        }

        log.error("Could not find a free tcp port");
        throw new NoFreePortException("Could not find a free tcp port");
    }

    /**
     * Returns a free UDP port by generating random ports within the specified range and opening/closing a socket on them
     * @param min Minimum port, inclusive
     * @param max Maximum port, exclusive
     * @return the discovered port
     * @throws NoFreePortException if no port could be found
     */
    public static int findFreeUDPPort(int min, int max) {

        for (int i = 0; i < 10000; i++) {
            int possiblePort = min + random.nextInt(max - min);
            try {
                DatagramSocket socket = new DatagramSocket(possiblePort);
                socket.close();
                return possiblePort;
            } catch (SocketException e) {
                log.trace("UDP port {} could not be used", i, e);
            }
        }

        log.error("Could not find a free udp port");
        throw new NoFreePortException("Could not find a free udp port");
    }
}
