package com.neuron.ai;

interface IShizukuShellService {
    void destroy() = 16777114;
    String runShell(String command) = 1;
    String getUidInfo() = 2;
}
