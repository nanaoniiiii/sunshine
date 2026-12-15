package com.alkaidlab.sunshine.service;

interface IUsbPermissionService {
    boolean grant(String deviceName, int deviceId, int vendorId, int productId, int expectedUid) = 0;
    void destroy() = 16777114;
}
