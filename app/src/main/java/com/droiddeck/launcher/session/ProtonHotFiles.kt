package com.droiddeck.launcher.session

/**
 * Files of Proton over 256 KB that games load as they start, from Wine's log of games of every kind, and those Proton
 * copies into a game's prefix at every start. No ending: a DLL.
 */
internal object ProtonHotFiles {
    private val programs = setOf("exe", "sys", "drv", "cpl", "ocx", "acm")

    val names: Set<String> = """
        actxprxy advapi32 advpack amd_ags_x64 atl100 avicap32 avrt bcrypt cabinet cfgmgr32 colorcnv combase comctl32
        comdlg32 coml2 compstui concrt140 crypt32 cryptbase cryptdlg cryptnet cryptui d3d11 d3d12 d3d12core d3d9 dbghelp
        devenum difxapi dinput8 dnsapi dsound dwmapi dxgi dxgkrnl.sys dxgmms1.sys explorer.exe fusion gdi32 gdiplus hid
        hidclass.sys hidparse.sys ieframe iexplore.exe imagehlp imm32 iphlpapi jsproxy kerberos kernel32 kernelbase
        l3codecx.ax libarm64ecfex libmono-2.0-x86 libwow64fex localspl lsass.exe lsteamclient mfasfsrcsnk mfh264enc
        mfmp4srcsnk mfplat mfreadwrite mfwmaaec mmdevapi mountmgr.sys mp3dmod mpr msacm32 msauddecmft mscoree msctf
        msctfp msdmo mshtml msi msimg32 msisip msmpeg2vdec mspatcha msv1_0 msvcp140 msvcrt msvdsp msvfw32 msvproc
        mswsock ndis.sys netapi32 netutils nsi nsiproxy.sys ntdll ntoskrnl.exe odbccp32 ole32 oleacc oleaut32 opengl32
        plugplay.exe propsys psapi qcap qedit quartz resampledmo rpcrt4 rpcss.exe rsaenh rsx rtworkq rundll32.exe
        sechost secur32 services.exe setupapi sharedgpures.sys shcore shell32 shfolder shlwapi spoolss steam.exe
        svchost.exe sxs tzres ucrtbase uiautomationcore urlmon user32 userenv uxtheme vcruntime140 vcruntime140_1
        version vidreszr vrclient_x64 vulkan-1 wbemprox wevtsvc win32k.sys win32u windows.gaming.input
        windows.gaming.ui.gamebar windowscodecs winealsa.drv wineboot.exe winebus.sys winedevice.exe winedmo winehid.sys
        wineopenxr wineps.drv winepulse.drv wineusb.sys winevulkan winex11.drv winexinput.sys winhttp wininet winmm
        winprint winspool.drv wintrust wintypes wldap32 wmadmod wmvdecod wow64 wow64win ws2_32 xinput1_3 xinput1_4
        xtajit64
        d3d8 d3d10 d3d10_1 d3d10core ddraw nvapi nvapi64 nvcuda nvofapi64 openvr_api_dxvk vrclient
    """.trim().split(Regex("\\s+")).mapTo(HashSet()) { if (it.substringAfterLast('.', "") in programs) it else "$it.dll" }
}
