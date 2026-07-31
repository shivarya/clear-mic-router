// Runs in a Shizuku user service under the shell uid, which holds BLUETOOTH_PRIVILEGED.
package com.clearmic.shizuku;

interface IHfpPolicyService {
    // Shizuku's convention: transaction 16777114 destroys the user service process.
    void destroy() = 16777114;

    // Set the call-audio profiles (HFP + LE Audio) of every currently connected headset to
    // CONNECTION_POLICY_FORBIDDEN. Returns a JSON array of
    // {addr, name, profile, prevPolicy, ok} for everything touched, so the app can persist
    // what to restore even if this process dies.
    String applyForbid() = 2;

    // Restore CONNECTION_POLICY_ALLOWED for the devices recorded in savedJson (the string
    // previously returned by applyForbid). Returns a JSON array of {addr, profile, ok}.
    String restore(String savedJson) = 3;

    // Human-readable snapshot of connected headsets + current policies, for diagnostics.
    String dumpStatus() = 4;

    // Pin the telephony/communication output strategy (STRATEGY_PHONE) to the connected
    // earbuds' A2DP so call *output* rides A2DP (media path, high quality) while the mic — with
    // HFP forbidden — falls to the phone's built-in mic. Needs MODIFY_AUDIO_ROUTING, which the
    // shell uid holds. Returns a JSON array of {addr, name, status} for each device pinned.
    String pinCallOutputToBuds() = 5;

    // Undo pinCallOutputToBuds: clear the STRATEGY_PHONE preferred-output override so call
    // output returns to the platform default. Returns a short JSON status object.
    String clearCallOutputPin() = 6;

    // The AudioDeviceInfo.TYPE_* the platform is ACTUALLY routing voice-call output to right
    // now (queried via getDevicesForAttributes(VOICE_COMMUNICATION)). Used to verify, mid-call,
    // whether the earbud-output pin actually took effect or the policy engine overrode it back
    // to the earpiece. Returns the int type, or -1 if unknown.
    int currentCallOutputType() = 7;
}
