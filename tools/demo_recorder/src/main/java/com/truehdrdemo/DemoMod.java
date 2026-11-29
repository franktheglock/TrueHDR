package com.truehdrdemo;

import net.fabricmc.api.ClientModInitializer;

public class DemoMod implements ClientModInitializer {
    @Override
    public void onInitializeClient() { Director.init(); }
}
