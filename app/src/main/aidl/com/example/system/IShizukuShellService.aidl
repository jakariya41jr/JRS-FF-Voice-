package com.example.system;

interface IShizukuShellService {
    void destroy() = 16777114;
    String exec(String command) = 1;
    int probeUid() = 2;
}
