#!/bin/bash
# Run on the Arch live system as root. WIPES the target disk.
# Usage: DISK=/dev/sda WIFI_SSID=xxx WIFI_PSK=xxx bash install-debian.sh
set -euo pipefail
DISK=${DISK:?set DISK}
MIRROR=${MIRROR:-https://mirrors.tuna.tsinghua.edu.cn/debian}
[ "$(cat /sys/block/$(basename $DISK)/removable)" = 0 ] || { echo "refusing removable disk"; exit 1; }
command -v debootstrap arch-chroot sgdisk mkfs.vfat mkfs.ext4 >/dev/null
sgdisk --zap-all "$DISK"
sgdisk -n1:0:+512M -t1:ef00 -n2:0:0 -t2:8300 "$DISK"
partprobe "$DISK"; sleep 2
P=$DISK; case $DISK in *nvme*|*mmcblk*) P=${DISK}p;; esac
mkfs.vfat -F32 ${P}1
mkfs.ext4 -F -L tvroot ${P}2
mount ${P}2 /mnt
mkdir -p /mnt/boot/efi && mount ${P}1 /mnt/boot/efi
debootstrap --arch=amd64 --components=main,non-free-firmware --include=locales,sudo,openssh-server,network-manager,wpasupplicant,firmware-realtek,firmware-misc-nonfree,linux-image-amd64,grub-efi-amd64,xorg,xinit,openbox,chromium,kodi,i965-va-driver,vainfo,pipewire-audio,wireplumber,pulseaudio-utils,xdotool,python3,powertop,fonts-noto-cjk,unclutter,bluez,rfkill \
  trixie /mnt "$MIRROR"
UUID_R=$(blkid -s UUID -o value ${P}2); UUID_E=$(blkid -s UUID -o value ${P}1)
cat > /mnt/etc/fstab <<F
UUID=$UUID_R / ext4 defaults,noatime 0 1
UUID=$UUID_E /boot/efi vfat umask=0077 0 2
F
echo tvbox > /mnt/etc/hostname
cp "$(dirname "$0")/remote.py" /mnt/opt/remote.py 2>/dev/null || { mkdir -p /mnt/opt; cp "$(dirname "$0")/remote.py" /mnt/opt/remote.py; }
[ -f /root/.ssh/authorized_keys ] && cp /root/.ssh/authorized_keys /mnt/root/authorized_keys
cp "$(dirname "$0")/chroot-setup.sh" /mnt/root/chroot-setup.sh
arch-chroot /mnt env WIFI_SSID="${WIFI_SSID:-}" WIFI_PSK="${WIFI_PSK:-}" bash /root/chroot-setup.sh
umount -R /mnt
echo DONE
