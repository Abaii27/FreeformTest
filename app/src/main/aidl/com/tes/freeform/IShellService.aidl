package com.tes.freeform;

interface IShellService {
    void destroy() = 16777114;   // kode khusus Shizuku
    String exec(String command) = 1;
}

