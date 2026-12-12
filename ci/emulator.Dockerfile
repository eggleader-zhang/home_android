FROM gitea/runner-images:ubuntu-24.04-v26.08.01@sha256:e77e2b1ebba51adb1c59d8eb185bc54e397b7e22442756aa7ea0e7b841fd2906
RUN sed -i -E 's@http://(archive|security).ubuntu.com/ubuntu/?@https://mirrors.aliyun.com/ubuntu/@g' /etc/apt/sources.list.d/ubuntu.sources && \
    export DEBIAN_FRONTEND=noninteractive && \
    apt-get -o Dir::Etc::sourcelist=sources.list.d/ubuntu.sources -o Dir::Etc::sourceparts=- -o Acquire::Retries=3 update && \
    apt-get install -y --no-install-recommends libpulse0 libnss3 libdrm2 libxi6 libxkbfile1 libxkbcommon0 libgl1 libvulkan1 libxcb-cursor0 libxcomposite1 libxrandr2 libxdamage1 libxtst6 libasound2t64 && \
    rm -rf /var/lib/apt/lists/*
ENV ANDROID_HOME=/sdk ANDROID_SDK_ROOT=/sdk ANDROID_AVD_HOME=/tmp/avd ANDROID_EMULATOR_USE_SYSTEM_LIBS=1
ENV PATH="/sdk/platform-tools:/sdk/emulator:${PATH}"
WORKDIR /device
