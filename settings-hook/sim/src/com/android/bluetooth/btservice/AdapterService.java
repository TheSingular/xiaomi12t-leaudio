package com.android.bluetooth.btservice;

public class AdapterService {
    public static AdapterService sAdapterService = new AdapterService();
    public int state = 12;

    public static synchronized AdapterService getAdapterService() {
        return sAdapterService;
    }

    public int getState() {
        return state;
    }
}
