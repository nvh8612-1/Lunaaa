package com.lunaa.app;

interface IShellService {
    String exec(String command);
    void watch(String pkg, boolean on);
}
