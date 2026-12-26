// What the page is running on, and the messages that differ between a phone and a computer.

/** "phone" on Android (phones and tablets), "computer" anywhere else. @param nav window.navigator */
export function hostKind(nav) {
    const android = nav.userAgentData?.platform === "Android" || /Android/.test(nav.userAgent || "");
    return android ? "phone" : "computer";
}

const MESSAGES = {
    computer: {
        notChosen: "No player was chosen. Plug it in, make sure USB debugging is on, and pick it from the list. If the list is empty, try another cable: some only charge.",
        busy: "Another program on this computer is already talking to the player. Close Android Studio and any phone tools, then try again. If you use adb, run 'adb kill-server' first.",
        refused: "This computer did not let the browser use the player. Unplug it, plug it back in and try again.",
    },
    phone: {
        notChosen: "No player was chosen. If the list was empty, check that USB debugging is on, then unplug both ends and plug this phone in first. If that doesn't help, set 'USB controlled by' to 'This device' in this phone's USB settings, or use a USB-C OTG adapter in this phone. Some cables only charge, so try another one too.",
        busy: "Another app on this phone may already be using the player. Close any USB or file transfer apps, unplug the player, plug it back in and try again.",
        refused: "This phone did not let the browser use the player. Try again, and tap OK when Android asks whether the browser can access it.",
    },
};

export function messagesFor(kind) {
    return MESSAGES[kind];
}
