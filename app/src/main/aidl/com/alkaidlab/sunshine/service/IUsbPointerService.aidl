package com.alkaidlab.sunshine.service;

interface IUsbPointerService {
    void start(IBinder owner, in int[] attachedUsbIds, int rotation) = 0;
    void configure(in int[] attachedUsbIds, int rotation) = 1;
    String status() = 2;
    void stop() = 3;
    void destroy() = 16777114;
}
