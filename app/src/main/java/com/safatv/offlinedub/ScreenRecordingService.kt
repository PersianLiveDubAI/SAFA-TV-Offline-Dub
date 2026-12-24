val samplesPerChannel = pcm.size / 2

if (samplesPerChannel > 0) {
    val leftChannel = ShortArray(samplesPerChannel)
    val rightChannel = ShortArray(samplesPerChannel)

    for (sample in 0 until samplesPerChannel) {
        leftChannel[sample] = pcm[sample * 2]
        rightChannel[sample] = pcm[sample * 2 + 1]
    }

    val encoded = encoder.encode(
        leftChannel,
        rightChannel,
        samplesPerChannel,
        mp3Bytes
    )

    if (encoded > 0) {
        out.write(mp3Bytes, 0, encoded)
    }
}
