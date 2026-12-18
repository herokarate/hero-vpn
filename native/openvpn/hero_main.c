/* Hero VPN (GPL-3.0): anchor translation unit.
 * The real main() is OpenVPN's (openvpn/src/openvpn/openvpn.c, GPL-2.0),
 * pulled in from the static core via --whole-archive. This file only
 * references it so the executable target has a TU of its own. */
extern int main(int argc, char *argv[]);
int hero_openvpn_anchor(void) { return (int)(long)&main; }
