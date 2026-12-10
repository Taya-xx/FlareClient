Texture2D<float4> Current : register(t0);
Texture2D<float4> Previous : register(t1);
RWTexture2D<float2> Motion : register(u0);
RWTexture2D<float> Depth : register(u1);
cbuffer Camera : register(b0) {
    float2 sourceSize;
    float2 motionSize;
    float2 cameraScale;
    float2 cameraOffset;
    uint resetHistory;
};

float luma(Texture2D<float4> image, float2 pixelPosition) {
    return dot(image.Load(int3(clamp((int2)pixelPosition, 0, (int2)sourceSize - 1), 0)).rgb,
        float3(0.299, 0.587, 0.114));
}

float errorAt(float2 current, float2 previous) {
    const int2 offsets[5] = {int2(0, 0), int2(-2, 0), int2(2, 0), int2(0, -2), int2(0, 2)};
    float cost = 0;
    [unroll]
    for (int i = 0; i < 5; ++i) {
        cost += abs(luma(Current, current + offsets[i])
            - luma(Previous, previous + offsets[i] * cameraScale));
    }
    return cost;
}

[numthreads(8, 8, 1)]
void main(uint3 id : SV_DispatchThreadID) {
    if (any(id.xy >= (uint2)motionSize)) return;
    // Mindustry's world sprites are drawn on the same orthographic plane.
    Depth[id.xy] = 0.5;
    if (resetHistory) {
        Motion[id.xy] = 0;
        return;
    }

    float2 uv = (id.xy + 0.5) / motionSize;
    float2 current = uv * sourceSize;
    float2 estimate = ((uv - 0.5) * cameraScale + 0.5 + cameraOffset) * sourceSize;
    float2 best = estimate;
    float bestCost = errorAt(current, estimate);

    // Camera reprojection supplies motion on static or ambiguous surfaces. The patch
    // search adds the motion of independently moving sprites in the composited scene.
    if (bestCost > 0.04 && all(estimate >= 3.0) && all(estimate < sourceSize - 3.0)) {
        [loop]
        for (int stride = 4; stride >= 1; stride /= 2) {
            float2 center = best;
            [unroll]
            for (int y = -1; y <= 1; ++y) {
                [unroll]
                for (int x = -1; x <= 1; ++x) {
                    if (x == 0 && y == 0) continue;
                    float2 candidate = center + float2(x, y) * stride;
                    if (any(candidate < 1) || any(candidate >= sourceSize - 1)) continue;
                    float cost = errorAt(current, candidate) + 0.008 * length(candidate - estimate);
                    if (cost < bestCost) {
                        best = candidate;
                        bestCost = cost;
                    }
                }
            }
        }
    }
    Motion[id.xy] = (best - current) / sourceSize;
}
