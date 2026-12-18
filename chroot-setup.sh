#!/bin/bash
set -euo pipefail
echo "en_US.UTF-8 UTF-8" > /etc/locale.gen; locale-gen
echo "Asia/Shanghai" > /etc/timezone; ln -sf /usr/share/zoneinfo/Asia/Shanghai /etc/localtime
useradd -m -s /bin/bash -G sudo,audio,video,input,plugdev tv
echo "tv:$(head -c18 /dev/urandom | base64)" | chpasswd   # random; SSH is key-only
mkdir -p /home/tv/.ssh
[ -f /root/authorized_keys ] && install -m600 -o tv -g tv /root/authorized_keys /home/tv/.ssh/authorized_keys
cat > /etc/ssh/sshd_config.d/10-tv.conf <<S
PasswordAuthentication no
PermitRootLogin no
S
echo "tv ALL=(ALL) NOPASSWD:/sbin/poweroff,/sbin/reboot,/usr/sbin/powertop" > /etc/sudoers.d/tv-power
grub-install --target=x86_64-efi --efi-directory=/boot/efi --removable
sed -i 's/^GRUB_CMDLINE_LINUX_DEFAULT=.*/GRUB_CMDLINE_LINUX_DEFAULT="quiet i915.enable_fbc=1 i915.enable_psr=0 pcie_aspm=force"/' /etc/default/grub
update-grub
# Wi-Fi (optional)
if [ -n "${WIFI_SSID:-}" ]; then
  mkdir -p /etc/NetworkManager/system-connections
  cat > /etc/NetworkManager/system-connections/home.nmconnection <<N
[connection]
id=home
type=wifi
autoconnect=true
[wifi]
ssid=$WIFI_SSID
[wifi-security]
key-mgmt=wpa-psk
psk=$WIFI_PSK
[ipv4]
method=auto
N
  chmod 600 /etc/NetworkManager/system-connections/home.nmconnection
fi
# Wi-Fi power save off: Realtek 8821CE is flaky with it on
mkdir -p /etc/NetworkManager/conf.d
printf "[connection]\nwifi.powersave=2\n" > /etc/NetworkManager/conf.d/wifi-powersave.conf
# Auto-login + X session: openbox + kodi, remote web page on :8080
mkdir -p /etc/systemd/system/getty@tty1.service.d
cat > /etc/systemd/system/getty@tty1.service.d/autologin.conf <<G
[Service]
ExecStart=
ExecStart=-/sbin/agetty --autologin tv --noclear %I \$TERM
G
echo '[ -z "$DISPLAY" ] && [ "$(tty)" = /dev/tty1 ] && { rm -f ~/.Xauthority*; exec startx; }' >> /home/tv/.bash_profile
cat > /home/tv/.xinitrc <<X
xset s off -dpms
unclutter -idle 3 &
python3 /opt/remote.py &
openbox &
exec kodi-standalone
X
cat > /etc/systemd/system/powertune.service <<T
[Unit]
Description=powertop auto-tune
[Service]
Type=oneshot
ExecStart=/usr/sbin/powertop --auto-tune
[Install]
WantedBy=multi-user.target
T
systemctl enable NetworkManager ssh powertune bluetooth
chown -R tv:tv /home/tv
