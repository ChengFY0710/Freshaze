// Copyright 2025, Christopher Banes and the Haze project contributors
// SPDX-License-Identifier: Apache-2.0

package dev.chrisbanes.haze.glass

internal object GlassShaders {
  // The detail early-out skips pixels beyond `detailWidth + maxPossibleDisplacement`. That bound
  // scales refraction by at most the localized refraction multiplier. In a merged field the
  // coverage displacement is also multiplied by a member's press scale, so a spring overshoot past
  // scale 1 can displace further than the bound allows. We accept this rather than widen the
  // bound: the detail envelope fades to zero at `detailWidth`, so a modest overshoot clips detail
  // that was judged imperceptible.
  fun buildFused(
    interactionOptics: Boolean = false,
    sharpDetail: Boolean = true,
    merged: Boolean = false,
    continuous: Boolean = false,
    coverageOutset: Boolean = false,
    overlapping: Boolean = false,
    curvature: Boolean = false,
  ): String = """
    uniform shader content;
    uniform float2 sampleSize;
    uniform float2 materialOrigin;
    uniform float2 materialSize;
    uniform float sampleStep;${captureBoundsUniform(coverageOutset)}
    uniform float refractionStrength;
    uniform float refractionFoldStrength;
    uniform float ambientResponse;
    uniform float edgeSoftness;
    uniform float shaderSilhouette;
    uniform float refractionHeight;
    uniform float edgeRefractionWidth;
    uniform float chromaticAberrationStrength;
    uniform vec4 cornerRadii;${ifContinuous(continuous, "\n    uniform vec4 cornerExponents;")}${ifCurvatureSingle(curvature, merged, "\n    uniform float4 cornerCurves[16];")}
    layout(color) uniform vec4 tintColor;
    // Declared as float because AGSL does not support int uniforms.
    uniform float surfaceProfile;
    // Declared as float because AGSL does not support int uniforms.
    uniform float chromaticAberrationMode;
    uniform float contrast;
    uniform float whitePoint;
    uniform float chromaMultiplier;
    uniform float refractionScale;
    uniform float contentNormalBlend;
    uniform float fresnelExponent;
    ${if (sharpDetail) {
    """
    uniform float detailWidth;
    uniform float detailIntensity;
    uniform float detailVisibility;
    """
  } else {
    ""
  }}
    ${if (interactionOptics) {
    interactionUniforms(
      includeRefraction = true,
      includeWhitePoint = true,
      includeLighting = false,
    ) + "uniform float interactionOpticalActive;"
  } else {
    ""
  }}

    vec2 materialCoord(vec2 coord) { return coord - materialOrigin; }

    vec2 clampSample(vec2 coord) {
      return ${refractionClamp(coverageOutset)};
    }

    vec2 clampMaterial(vec2 coord) {
      return clamp(coord, vec2(0.0), materialSize);
    }

    ${sdfHelpers(continuous, overlapping, curvature, merged)}${mergedShapeHelpers(merged, continuous, tint = true, overlapping = overlapping, curvature = curvature)}${if (merged) MERGED_OPTICAL_HELPERS else ""}

    ${surfaceAndDisplacementHelpers(merged, continuous, overlapping, curvature)}

    ${if (interactionOptics) interactionFalloffHelper() else ""}

    vec4 sampleDepth(vec2 coord) {
      return content.eval(clampSample(coord));
    }

    ${opticalHelpers(merged, continuous, curvature)}

    vec4 main(vec2 coord) {
      vec2 localCoord = materialCoord(coord);
      vec2 halfSize = materialSize * 0.5;
      vec2 centeredCoord = localCoord - halfSize;
      ${if (merged) {
    """
      vec4 memberDistancesAtCoord = memberDistances(localCoord);
      float outputSd = shapeSdFromDistances(memberDistancesAtCoord);
      """
  } else {
    "float outputSd = ${shapeSd(merged, "localCoord", continuous)};"
  }}
      float coverage = mix(${coverage("outputSd", coverageOutset)}, 1.0, 1.0 - shaderSilhouette);
      if (coverage <= 0.0) return vec4(0.0);

      float outputDistToEdge = max(-outputSd, 0.0);
      float shapeMask = shaderSilhouette < 0.5 || edgeSoftness <= 0.0
        ? 1.0
        : smootherstep(clamp(outputDistToEdge / max(edgeSoftness, 0.0001), 0.0, 1.0));
      ${if (merged) {
    """
      vec4 w = memberWeightsFromDistances(memberDistancesAtCoord);
      vec2 memberOptics = mergedOpticalValues(localCoord, w);
      float localizedRefractionMultiplier = memberOptics.x;
      float localizedWhitePoint = clamp(whitePoint + memberOptics.y, -1.0, 1.0);
      """
  } else if (interactionOptics) {
    """
      float localizedRefractionMultiplier = 1.0;
      float localizedWhitePoint = whitePoint;
      if (interactionOpticalActive > 0.5) {
        float interactionWeight = interactionFalloff(coord);
        localizedRefractionMultiplier =
          mix(1.0, interactionRefractionMultiplier, interactionWeight);
        localizedWhitePoint = clamp(
          whitePoint + interactionWhitePointDelta * interactionWeight,
          -1.0,
          1.0
        );
      }
      """
  } else {
    ""
  }}
      float fieldWeight = ${fieldWeight(merged)};
      float opticalDistance =
        opticalDistanceFromSignedDistance(localCoord, outputSd, fieldWeight);
      float heightNorm = surfaceHeightNormFromOpticalDistance(opticalDistance);
      ${mergedSampleDeclarations(merged, continuous)}vec2 displacement = refractionDisplacement(
        localCoord,
        heightNorm,
        edgeRefractionWidth >= 0.0 ? outputDistToEdge : opticalDistance,
        ${if (interactionOptics || merged) "localizedRefractionMultiplier" else "1.0"},
        fieldWeight${sampleDisplacementArgument(merged, continuous)}
      );
      vec2 refractCoord = clampSample(${refractedSample(merged)});

      float cornerWeight = ${cornerWeight(merged)};
      vec2 chromaOffset =
        ${sampledDisplacement(merged)} * chromaticAberrationStrength * 0.5 * cornerWeight;
      vec4 refractedCenter = sampleDepth(refractCoord);
      vec3 refractedStraightColor =
        sampleChroma(refractCoord, chromaOffset, refractedCenter);

      float ambient = 1.0;
      if (ambientResponse > 0.0) {
        float clampedAmbientResponse = clamp(ambientResponse, 0.0, 1.0);
        if (fresnelExponent == 0.0) {
          ambient = 1.0 + clampedAmbientResponse;
        } else {
          vec2 gradient = surfaceLightingGradient(localCoord, outputSd, fieldWeight${if (merged) ", w" else ""}${sharedGradientArgument(merged, continuous)});
          vec3 shapeNormal = normalize(vec3(-gradient.x, -gradient.y, 1.0));
          vec3 normal = shapeNormal;
          if (contentNormalBlend > 0.0) {
            vec3 contentNormal = computeContentNormal(refractCoord, refractedCenter);
            normal = normalize(mix(shapeNormal, contentNormal, contentNormalBlend));
          }
          float fresnelBase =
            1.0 - clamp(dot(normal, vec3(0.0, 0.0, 1.0)), 0.0, 1.0);
          float fresnel = fresnelExponent == 3.0
            ? fresnelBase * fresnelBase * fresnelBase
            : pow(fresnelBase, fresnelExponent);
          ambient = mix(1.0, 1.0 + fresnel, clampedAmbientResponse);
        }
      }
      vec3 gradedColor = applyColorGrading(
        refractedStraightColor,
        ${if (interactionOptics || merged) "localizedWhitePoint" else "whitePoint"}
      );
      gradedColor = clamp(gradedColor, 0.0, 1.0);
      ${tintedColor(merged)}
      vec4 opticalColor = premultiply(applyAmbient(tintedColor, ambient), refractedCenter.a);
      if (shapeMask < 1.0) {
        opticalColor = mix(sampleDepth(${unrefractedSample(merged)}), opticalColor, shapeMask);
      }

      ${if (sharpDetail) {
    """
      float detailAlpha = 0.0;
      float maxPossibleDisplacement = min(
        ${if (interactionOptics || merged) {
      "abs(refractionScale * refractionStrength) * max(1.0, localizedRefractionMultiplier)"
    } else {
      "abs(refractionScale * refractionStrength)"
    }},
        length(sampleSize)
      );
      if (outputDistToEdge <= detailWidth + maxPossibleDisplacement) {
        vec2 refractedLocalCoord = localCoord + displacement;
        float refractedSd = ${shapeSd(merged, "refractedLocalCoord", continuous)};
        float sourceDistToEdge = max(-refractedSd, 0.0);
        float sourceShapeMask = shaderSilhouette < 0.5 || edgeSoftness <= 0.0
          ? 1.0
          : smootherstep(clamp(sourceDistToEdge / max(edgeSoftness, 0.0001), 0.0, 1.0));
        float detailRamp = max(detailWidth * 0.25, 0.0001);
        float innerEnvelope = smootherstep(
          clamp((sourceDistToEdge - detailWidth * 0.5) / detailRamp, 0.0, 1.0)
        );
        float outerEnvelope = 1.0 - smootherstep(
          clamp(sourceDistToEdge / max(detailWidth, 0.0001), 0.0, 1.0)
        );
        detailAlpha =
          sourceShapeMask * innerEnvelope * outerEnvelope * detailIntensity * detailVisibility;
      }
      opticalColor *= 1.0 - detailAlpha;
      """
  } else {
    ""
  }}
      return opticalColor.a > 0.0 ? opticalColor * coverage : vec4(0.0);
    }
  """

  /**
   * The fused program for continuous corners with circular optics (#1766): coverage, and so the
   * silhouette and its edge softness, use the exact continuous corner, while refraction, lighting
   * and detail use circular corners of the nominal radius, which stay within 0.023× the radius of
   * the continuous edge. It is the circular program with its corner uniforms renamed, so
   * `cornerRadii`, `cornerExponents`, `memberRadii` and `memberCornerExponents` keep their
   * continuous meaning and the circular radii arrive as `circularCornerRadii` and
   * `memberCircularRadii`.
   *
   * For [curvature] corners the silhouette is kyant shapes' exact continuous-curvature corner,
   * carried by `cornerCurves` (or `memberCornerCurves`, `memberCornerKinds` and
   * `memberCornerExponents` for a merged field), while refraction, lighting and detail keep the
   * circular radii `cornerRadii` and `memberRadii` hold here.
   */
  fun buildFusedWithCircularOptics(
    interactionOptics: Boolean = false,
    sharpDetail: Boolean = true,
    merged: Boolean = false,
    coverageOutset: Boolean = false,
    overlapping: Boolean = false,
    curvature: Boolean = false,
  ): String = withCircularOptics(
    buildFused(interactionOptics, sharpDetail, merged, continuous = false, coverageOutset = coverageOutset),
    merged,
    overlapping,
    curvature,
    if (merged) {
      listOf("memberDistancesAtCoord = memberDistances(localCoord);" to "memberDistancesAtCoord = silhouetteMemberDistances(localCoord);")
    } else if (curvature) {
      listOf(CIRCULAR_OUTPUT_SD to CURVATURE_SILHOUETTE_OUTPUT_SD)
    } else {
      listOf(CIRCULAR_OUTPUT_SD to SILHOUETTE_OUTPUT_SD)
    },
  )

  /**
   * The refraction-detail program paired with [buildFusedWithCircularOptics]. The fused pass
   * removes its detail alpha and this pass adds it back, so both use the same silhouette distances
   * for coverage, displacement and member weights, and circular corners where the refracted
   * sample lands.
   */
  fun buildRefractionDetailWithCircularOptics(
    interactive: Boolean = false,
    merged: Boolean = false,
    coverageOutset: Boolean = false,
    overlapping: Boolean = false,
    curvature: Boolean = false,
  ): String = withCircularOptics(
    buildRefractionDetail(interactive, coverageOnly = false, merged = merged, continuous = false, coverageOutset = coverageOutset),
    merged,
    overlapping,
    curvature,
    if (merged) {
      listOf(
        "float outputSd = shapeSd(localCoord);" to
          "vec4 silhouetteDistances = silhouetteMemberDistances(localCoord);\n      float outputSd = shapeSdFromDistances(silhouetteDistances);",
        "vec4 w = memberWeights(localCoord);" to "vec4 w = memberWeightsFromDistances(silhouetteDistances);",
      )
    } else if (curvature) {
      listOf(CIRCULAR_OUTPUT_SD to CURVATURE_SILHOUETTE_OUTPUT_SD)
    } else {
      listOf(CIRCULAR_OUTPUT_SD to SILHOUETTE_OUTPUT_SD)
    },
  )

  private const val CIRCULAR_OUTPUT_SD = "float outputSd = sdRoundedRect(localCoord, materialSize, circularCornerRadii);"
  private const val SILHOUETTE_OUTPUT_SD = "float outputSd = silhouetteSd(localCoord, materialSize, cornerRadii, cornerExponents);"
  private const val CURVATURE_SILHOUETTE_OUTPUT_SD = "float outputSd = silhouetteSd(localCoord, materialSize, cornerRadii);"

  /** Renames a circular program's corner uniforms and swaps each replacement's distance for the continuous silhouette's. */
  private fun withCircularOptics(
    source: String,
    merged: Boolean,
    overlapping: Boolean,
    curvature: Boolean,
    replacements: List<Pair<String, String>>,
  ): String {
    var circular = source.replace("cornerRadii", "circularCornerRadii").replace("memberRadii", "memberCircularRadii")
    val silhouette = if (curvature) {
      curvatureSilhouette(merged)
    } else {
      val silhouetteSd = (if (overlapping) OVERLAPPING_SD_ROUNDED_RECT else CONTINUOUS_SD_ROUNDED_RECT)
        .substringAfter("vec2 cornerNormal")
        .substringAfter("}\n")
        .replace("roundedCornerSd(", "silhouetteCornerSd(")
        .replace("sdRoundedRect(", "silhouetteSd(")
      // Android rejects setting an undeclared uniform, and the continuous setters upload these.
      """
    uniform vec4 cornerRadii;
    uniform vec4 cornerExponents;
    """ + if (merged) {
        """
    uniform float4 memberRadii[4];
    uniform float4 memberCornerExponents[4];
    $silhouetteSd

    vec4 silhouetteMemberDistances(vec2 localCoord) {
      vec4 d = vec4(0.0);
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        d[i] = silhouetteSd(localCoord - memberRects[i].xy, memberRects[i].zw, memberRadii[i], memberCornerExponents[i]);
      }
      return d;
    }
      """
      } else {
        silhouetteSd
      }
    }
    for ((from, to) in replacements + ("vec4 main(vec2 coord)" to "$silhouette\n    vec4 main(vec2 coord)")) {
      check(circular.split(from).size == 2) { "expected one '$from'" }
      circular = circular.replace(from, to)
    }
    return circular
  }

  fun buildBlur(horizontal: Boolean, progressive: Boolean = false, clampToMaterial: Boolean = false): String {
    val samples = buildString {
      repeat(SemanticBlurKernel.MAX_TAP_PAIRS) { index ->
        val direction = if (horizontal) {
          "vec2(offset$index * blurScale, 0.0)"
        } else {
          "vec2(0.0, offset$index * blurScale)"
        }
        appendLine("if (weight$index > 0.0) {")
        appendLine("  vec2 direction$index = $direction;")
        appendLine("  result += weight$index * content.eval(clampSample(coord - direction$index));")
        appendLine("  result += weight$index * content.eval(clampSample(coord + direction$index));")
        appendLine("}")
      }
    }
    val tapUniforms = buildString {
      repeat(SemanticBlurKernel.MAX_TAP_PAIRS) { index ->
        appendLine("uniform float offset$index;")
        appendLine("uniform float weight$index;")
      }
    }
    return """
      uniform shader content;
      ${if (progressive) "uniform shader mask;" else ""}
      uniform float2 sampleSize;
      uniform float2 materialOrigin;
      ${if (progressive) "uniform float maskCoordinateScale;" else ""}
      uniform float centerWeight;
      uniform float sourceIsOpaque;${if (clampToMaterial) "\n      uniform float2 materialSize;" else ""}
      $tapUniforms

      vec2 clampSample(vec2 coord) {
        return ${clampSampleExpression(if (clampToMaterial) SampleClamp.Material else SampleClamp.Sample)};
      }

      vec4 main(vec2 coord) {
        float blurScale = ${if (progressive) "clamp(mask.eval(max(coord - materialOrigin, vec2(0.0)) * maskCoordinateScale).a, 0.0, 1.0)" else "1.0"};
        ${if (progressive) "if (blurScale <= 0.0001) { return content.eval(clampSample(coord)); }" else ""}
        vec4 result = content.eval(clampSample(coord)) * centerWeight;
        $samples
        // Runtime image filters can crop the child to the requested output, even with padded
        // captures. For an opaque source, lost alpha identifies unavailable taps. Normalize
        // the surviving samples rather than introducing a dark band that refraction pulls inwards.
        // This is a truncated-kernel boundary rule; it does not reconstruct missing colours.
        if (sourceIsOpaque > 0.5 && result.a > 0.0001) {
          return vec4(result.rgb / result.a, 1.0);
        }
        return result.a > 0.0 ? result : vec4(0.0);
      }
    """
  }

  fun buildOptical(
    interactive: Boolean = false,
    merged: Boolean = false,
    continuous: Boolean = false,
    coverageOutset: Boolean = false,
    overlapping: Boolean = false,
    curvature: Boolean = false,
  ): String = """
    uniform shader content;
    uniform float2 sampleSize;
    uniform float2 materialOrigin;
    uniform float2 materialSize;
    uniform float sampleStep;${captureBoundsUniform(coverageOutset)}
    uniform float refractionStrength;
    uniform float refractionFoldStrength;
    uniform float ambientResponse;
    uniform float edgeSoftness;
    uniform float shaderSilhouette;
    uniform float refractionHeight;
    uniform float edgeRefractionWidth;
    uniform float chromaticAberrationStrength;
    uniform vec4 cornerRadii;${ifContinuous(continuous, "\n    uniform vec4 cornerExponents;")}${ifCurvatureSingle(curvature, merged, "\n    uniform float4 cornerCurves[16];")}
    layout(color) uniform vec4 tintColor;
    // Declared as float because AGSL does not support int uniforms.
    uniform float surfaceProfile;
    // Declared as float because AGSL does not support int uniforms.
    uniform float chromaticAberrationMode;
    uniform float contrast;
    uniform float whitePoint;
    uniform float chromaMultiplier;
    uniform float refractionScale;
    uniform float contentNormalBlend;
    uniform float fresnelExponent;
    ${if (interactive) interactionUniforms(includeRefraction = true, includeWhitePoint = true, includeLighting = false) else ""}

    vec2 materialCoord(vec2 coord) { return coord - materialOrigin; }

    vec2 clampSample(vec2 coord) {
      return ${refractionClamp(coverageOutset)};
    }

    vec2 clampMaterial(vec2 coord) {
      return clamp(coord, vec2(0.0), materialSize);
    }

    ${sdfHelpers(continuous, overlapping, curvature, merged)}${mergedShapeHelpers(merged, continuous, tint = true, overlapping = overlapping, curvature = curvature)}${if (merged) MERGED_OPTICAL_HELPERS else ""}

    ${surfaceAndDisplacementHelpers(merged, continuous, overlapping, curvature)}

    ${if (interactive) interactionFalloffHelper() else ""}

    vec4 sampleDepth(vec2 coord) {
      return content.eval(clampSample(coord));
    }

    ${opticalHelpers(merged, continuous, curvature)}

    vec4 main(vec2 coord) {
      vec2 localCoord = materialCoord(coord);
      vec2 halfSize = materialSize * 0.5;
      vec2 centeredCoord = localCoord - halfSize;
      ${if (merged) {
    """
      vec4 memberDistancesAtCoord = memberDistances(localCoord);
      float sd = shapeSdFromDistances(memberDistancesAtCoord);
      """
  } else {
    "float sd = ${shapeSd(merged, "localCoord", continuous)};"
  }}
      float coverage = mix(${coverage("sd", coverageOutset)}, 1.0, 1.0 - shaderSilhouette);
      if (coverage <= 0.0) return vec4(0.0);

      float distToEdge = max(-sd, 0.0);
      float shapeMask = shaderSilhouette < 0.5 || edgeSoftness <= 0.0
        ? 1.0
        : smootherstep(clamp(distToEdge / max(edgeSoftness, 0.0001), 0.0, 1.0));
      ${if (merged) {
    """
      vec4 w = memberWeightsFromDistances(memberDistancesAtCoord);
      vec2 memberOptics = mergedOpticalValues(localCoord, w);
      float localizedRefractionMultiplier = memberOptics.x;
      float localizedWhitePoint = clamp(whitePoint + memberOptics.y, -1.0, 1.0);
      """
  } else if (interactive) {
    """
      float interactionWeight = interactionFalloff(coord);
      float localizedRefractionMultiplier =
        mix(1.0, interactionRefractionMultiplier, interactionWeight);
      float localizedWhitePoint = clamp(
        whitePoint + interactionWhitePointDelta * interactionWeight,
        -1.0,
        1.0
      );
      """
  } else {
    ""
  }}

      float fieldWeight = ${fieldWeight(merged)};
      float opticalDistance =
        opticalDistanceFromSignedDistance(localCoord, sd, fieldWeight);
      float heightNorm = surfaceHeightNormFromOpticalDistance(opticalDistance);
      ${mergedSampleDeclarations(merged, continuous)}vec2 displacement = refractionDisplacement(
        localCoord,
        heightNorm,
        edgeRefractionWidth >= 0.0 ? distToEdge : opticalDistance,
        ${if (interactive || merged) "localizedRefractionMultiplier" else "1.0"},
        fieldWeight${sampleDisplacementArgument(merged, continuous)}
      );
      vec2 refractCoord = clampSample(${refractedSample(merged)});

      float cornerWeight = ${cornerWeight(merged)};
      vec2 chromaOffset = ${sampledDisplacement(merged)} * chromaticAberrationStrength * 0.5 * cornerWeight;
      vec4 refractedCenterSample = sampleDepth(refractCoord);
      vec3 refractedStraightColor =
        sampleChroma(refractCoord, chromaOffset, refractedCenterSample);

      float ambient = 1.0;
      if (ambientResponse > 0.0) {
        float clampedAmbientResponse = clamp(ambientResponse, 0.0, 1.0);
        if (fresnelExponent == 0.0) {
          ambient = 1.0 + clampedAmbientResponse;
        } else {
          vec2 gradient = surfaceLightingGradient(localCoord, sd, fieldWeight${if (merged) ", w" else ""}${sharedGradientArgument(merged, continuous)});
          vec3 shapeNormal = normalize(vec3(-gradient.x, -gradient.y, 1.0));
          vec3 normal = shapeNormal;
          if (contentNormalBlend > 0.0) {
            vec3 contentNormal = computeContentNormal(refractCoord, refractedCenterSample);
            normal = normalize(mix(shapeNormal, contentNormal, contentNormalBlend));
          }
          float fresnelBase = 1.0 - clamp(dot(normal, vec3(0.0, 0.0, 1.0)), 0.0, 1.0);
          float fresnel = fresnelExponent == 3.0
            ? fresnelBase * fresnelBase * fresnelBase
            : pow(fresnelBase, fresnelExponent);
          ambient = mix(1.0, 1.0 + fresnel, clampedAmbientResponse);
        }
      }
      vec3 opticalColor = refractedStraightColor;
      vec3 gradedColor = applyColorGrading(
        opticalColor,
        ${if (interactive || merged) "localizedWhitePoint" else "whitePoint"}
      );
      gradedColor = clamp(gradedColor, 0.0, 1.0);
      ${tintedColor(merged)}
      vec3 finalStraightColor = applyAmbient(tintedColor, ambient);
      vec4 processedColor = premultiply(finalStraightColor, refractedCenterSample.a);
      if (shapeMask >= 1.0) {
        return processedColor.a > 0.0 ? processedColor * coverage : vec4(0.0);
      }
      vec4 baseSample = content.eval(clampSample(${unrefractedSample(merged)}));
      vec4 composedColor = mix(baseSample, processedColor, shapeMask);
      return composedColor.a > 0.0 ? composedColor * coverage : vec4(0.0);
    }
  """

  // The refraction-detail early-out skips pixels beyond `detailWidth + maxPossibleDisplacement`. That bound
  // scales refraction by at most the localized refraction multiplier. In a merged field the
  // coverage displacement is also multiplied by a member's press scale, so a spring overshoot past
  // scale 1 can displace further than the bound allows. We accept this rather than widen the
  // bound: the detail envelope fades to zero at `detailWidth`, so a modest overshoot clips detail
  // that was judged imperceptible.
  fun buildRefractionDetail(
    interactive: Boolean = false,
    coverageOnly: Boolean = false,
    merged: Boolean = false,
    continuous: Boolean = false,
    coverageOutset: Boolean = false,
    overlapping: Boolean = false,
    curvature: Boolean = false,
  ): String = """
    uniform shader content;
    uniform float2 sampleSize;
    uniform float2 materialOrigin;
    uniform float2 materialSize;
    uniform float sampleStep;${captureBoundsUniform(coverageOutset)}
    uniform float refractionStrength;
    uniform float refractionFoldStrength;
    uniform float edgeSoftness;
    uniform float shaderSilhouette;
    uniform float refractionHeight;
    uniform float edgeRefractionWidth;
    uniform vec4 cornerRadii;${ifContinuous(continuous, "\n    uniform vec4 cornerExponents;")}${ifCurvatureSingle(curvature, merged, "\n    uniform float4 cornerCurves[16];")}
    // Declared as float because AGSL does not support int uniforms.
    uniform float surfaceProfile;
    uniform float refractionScale;
    uniform float detailWidth;
    uniform float detailIntensity;
    uniform float detailVisibility;
    ${if (interactive) interactionUniforms(includeRefraction = true, includeWhitePoint = false, includeLighting = false) else ""}

    vec2 materialCoord(vec2 coord) { return coord - materialOrigin; }

    ${if (coverageOnly) {
    ""
  } else {
    """
    vec2 clampSample(vec2 coord) {
      return ${refractionClamp(coverageOutset)};
    }
    """
  }}

    ${sdfHelpers(continuous, overlapping, curvature, merged)}${mergedShapeHelpers(merged, continuous, overlapping = overlapping, curvature = curvature)}${if (merged) MERGED_OPTICAL_HELPERS else ""}

    ${surfaceAndDisplacementHelpers(merged, continuous, overlapping, curvature)}

    ${if (interactive) interactionFalloffHelper() else ""}

    vec4 main(vec2 coord) {
      vec2 localCoord = materialCoord(coord);
      float outputSd = ${shapeSd(merged, "localCoord", continuous)};
      float coverage = mix(${coverage("outputSd", coverageOutset)}, 1.0, 1.0 - shaderSilhouette);
      if (coverage <= 0.0) return vec4(0.0);

      float outputDistToEdge = max(-outputSd, 0.0);
      ${if (merged) {
    """
      vec4 w = memberWeights(localCoord);
      float localizedRefractionMultiplier = mergedOpticalValues(localCoord, w).x;
      """
  } else if (interactive) {
    """
      float interactionWeight = interactionFalloff(coord);
      float localizedRefractionMultiplier =
        mix(1.0, interactionRefractionMultiplier, interactionWeight);
      """
  } else {
    ""
  }}
      float sampleDiagonal = length(sampleSize);
      float maxPossibleDisplacement = min(
        abs(refractionScale * refractionStrength)${if (interactive || merged) " * max(1.0, localizedRefractionMultiplier)" else ""},
        sampleDiagonal
      );
      if (outputDistToEdge > detailWidth + maxPossibleDisplacement) return vec4(0.0);

      float fieldWeight = ${fieldWeight(merged)};
      float opticalDistance =
        opticalDistanceFromSignedDistance(localCoord, outputSd, fieldWeight);
      float heightNorm = surfaceHeightNormFromOpticalDistance(opticalDistance);
      ${mergedSampleDeclarations(merged, continuous, sampling = !coverageOnly)}vec2 displacement = refractionDisplacement(
        localCoord,
        heightNorm,
        edgeRefractionWidth >= 0.0 ? outputDistToEdge : opticalDistance,
        ${if (interactive || merged) "localizedRefractionMultiplier" else "1.0"},
        fieldWeight${sampleDisplacementArgument(merged, continuous)}
      );
      ${if (coverageOnly) "" else "vec2 refractCoord = clampSample(${refractedSample(merged)});"}
      vec2 refractedLocalCoord = localCoord + displacement;
      float refractedSd = ${shapeSd(merged, "refractedLocalCoord", continuous)};
      float sourceDistToEdge = max(-refractedSd, 0.0);
      float sourceShapeMask = shaderSilhouette < 0.5 || edgeSoftness <= 0.0
        ? 1.0
        : smootherstep(clamp(sourceDistToEdge / max(edgeSoftness, 0.0001), 0.0, 1.0));
      float detailRamp = max(detailWidth * 0.25, 0.0001);
      float innerEnvelope = smootherstep(
        clamp((sourceDistToEdge - detailWidth * 0.5) / detailRamp, 0.0, 1.0)
      );
      float outerEnvelope = 1.0 - smootherstep(
        clamp(sourceDistToEdge / max(detailWidth, 0.0001), 0.0, 1.0)
      );
      float detailAlpha = sourceShapeMask * innerEnvelope * outerEnvelope * detailIntensity * detailVisibility;
      if (detailAlpha <= 0.0) return vec4(0.0);

      ${if (coverageOnly) {
    // DstOut removes a fraction of an optical layer that already has shape coverage.
    // Applying coverage here too would leave excess optical colour at the boundary.
    "return vec4(vec3(detailAlpha), detailAlpha);"
  } else {
    """
      vec4 sharpSample = content.eval(refractCoord);
      vec4 detailColor = sharpSample * (detailAlpha * coverage);
      return detailColor.a > 0.0 ? detailColor : vec4(0.0);
      """
  }}
    }
  """

  fun buildInteractionLighting(
    merged: Boolean = false,
    continuous: Boolean = false,
    overlapping: Boolean = false,
    curvature: Boolean = false,
  ): String = """
    uniform shader content;
    uniform float2 materialOrigin;
    uniform float2 materialSize;
    uniform vec4 cornerRadii;${ifContinuous(continuous, "\n    uniform vec4 cornerExponents;")}${ifCurvatureSingle(curvature, merged, "\n    uniform float4 cornerCurves[16];")}
    uniform float edgeSoftness;
    ${if (merged) "" else interactionUniforms(includeRefraction = false, includeWhitePoint = false, includeLighting = true)}

    ${sdfHelpers(continuous, overlapping, curvature, merged)}${if (merged) mergedFieldHelpers(continuous, overlapping, curvature) + MERGED_LIGHTING_HELPERS else ""}

    ${if (merged) "" else interactionFalloffHelper()}

    vec4 main(vec2 coord) {
      vec2 localCoord = coord - materialOrigin;
      float sd = ${shapeSd(merged, "localCoord", continuous)};
      if (sd > 0.0) return vec4(0.0);
      float shapeMask = edgeSoftness <= 0.0
        ? 1.0
        : smootherstep(clamp(max(-sd, 0.0) / max(edgeSoftness, 0.0001), 0.0, 1.0));
      float light = ${if (merged) "memberLight(localCoord)" else "interactionFalloff(coord) * interactionLightingIntensity"} * shapeMask;
      float contentAlpha = content.eval(coord).a;
      float alpha = light * 0.32 * contentAlpha;
      return vec4(vec3(alpha), alpha);
    }
  """

  fun buildInteractionOutputComposite(): String = """
    uniform shader content;
    uniform float2 interactionPosition;
    uniform float interactionRadius;
    uniform float featherWidth;

    vec4 main(vec2 coord) {
      vec4 color = content.eval(coord);
      if (color.a <= 0.0001) return vec4(0.0);

      float distanceToEdge = interactionRadius - distance(coord, interactionPosition);
      float mask = smoothstep(0.0, max(featherWidth, 0.0001), distanceToEdge);
      return vec4((color.rgb / color.a) * mask, mask);
    }
  """

  fun buildRim(
    merged: Boolean = false,
    continuous: Boolean = false,
    overlapping: Boolean = false,
    curvature: Boolean = false,
  ): String = """
    uniform shader content;
    uniform float2 sampleSize;
    uniform float2 materialOrigin;
    uniform float2 materialSize;
    uniform float sampleStep;
    uniform vec4 cornerRadii;${ifContinuous(continuous, "\n    uniform vec4 cornerExponents;")}${ifCurvatureSingle(curvature, merged, "\n    uniform float4 cornerCurves[16];")}
    uniform float specularIntensity;
    layout(color) uniform vec4 edgeShadow;
    uniform float specularExponent;
    uniform float edgeSoftness;
    ${if (merged) "uniform float2 memberStaticLightPositions[4];" else "uniform float2 lightPosition;"}
    uniform float rimHighlightIntensity;
    uniform float rimHighlightWidth;
    uniform float rimHighlightSides;
    layout(color) uniform vec4 edgeOutline;
    uniform float edgeOutlineWidth;
    uniform float edgeOutlineTopAndBottomStrength;${if (merged) "" else "\n    uniform float outlinePixelWidth;"}
    uniform float coversNodeBoundEdges;

    vec2 materialCoord(vec2 coord) { return coord - materialOrigin; }

    vec2 clampMaterial(vec2 coord) {
      return clamp(coord, vec2(0.0), materialSize);
    }

    ${sdfShapeHelpers(continuous, overlapping, curvature, merged)}${mergedShapeHelpers(merged, continuous, overlapping = overlapping, curvature = curvature)}

    float materialSdf(vec2 localCoord) {
      return ${shapeSd(merged, "localCoord", continuous)};
    }

    vec2 sdfGradient(vec2 localCoord) {
      float left = materialSdf(${clampMaterial(merged, "localCoord - vec2(sampleStep, 0.0)")});
      float right = materialSdf(${clampMaterial(merged, "localCoord + vec2(sampleStep, 0.0)")});
      float up = materialSdf(${clampMaterial(merged, "localCoord - vec2(0.0, sampleStep)")});
      float down = materialSdf(${clampMaterial(merged, "localCoord + vec2(0.0, sampleStep)")});
      return vec2(right - left, down - up) * (0.5 / max(sampleStep, 0.0001));
    }
$OUTLINE_GRADIENT
    vec4 main(vec2 coord) {
      vec2 localCoord = materialCoord(coord);
      float sd = materialSdf(localCoord);
      float coverage = shapeCoverage(sd, sampleStep * 0.5);
      // Match the body's node-bound coverage inside the shape (#1798), so neither the outline nor a
      // halved rim shows on the outermost pixel. Outside the shape the outline keeps its full band.
      if (coversNodeBoundEdges > 0.5 && sd < 0.0 && coverage < 1.0) {
        coverage = mix(coverage, 1.0, ${onMaterialRectangle("sd")});
      }
      // A hard band just outside the shape, complementing its coverage so the two leave no seam.
      vec4 outline = vec4(0.0);
      if (edgeOutlineWidth > 0.0) {${if (merged) "" else nodeBoundOutlineCoverage()}
        float outlineAlpha =
          edgeOutline.a * (1.0 - coverage) * ${if (merged) "shapeCoverage(sd - edgeOutlineWidth, sampleStep * 0.5)" else "outlineCoverage"};
        if (edgeOutlineTopAndBottomStrength < 1.0 && outlineAlpha > 0.0) {
          // Sides keep full strength; top and bottom scale by edgeOutlineTopAndBottomStrength.
          vec2 outlineNormal = safeNormalize(outlineGradient(localCoord), vec2(1.0, 0.0));
          outlineAlpha *= outlineNormal.x * outlineNormal.x +
            edgeOutlineTopAndBottomStrength * outlineNormal.y * outlineNormal.y;
        }
        outline = vec4(edgeOutline.rgb * outlineAlpha, outlineAlpha);
      }
      if (coverage <= 0.0) return outline;

      float edgeWidth = max(edgeSoftness, sampleStep);
      float edge = 1.0 - smootherstep(clamp(-sd / max(edgeWidth, 0.0001), 0.0, 1.0));
      float highlightBand = 0.0;
      if (rimHighlightIntensity > 0.0 && rimHighlightWidth > 0.0) {
        highlightBand = 1.0 - smoothstep(max(rimHighlightWidth - sampleStep, 0.0), rimHighlightWidth, -sd);
      }
      if (edge <= 0.0 && highlightBand <= 0.0) return outline;
      vec2 gradient = sdfGradient(localCoord);
      vec3 normal = normalize(vec3(-gradient.x, -gradient.y, 1.0));
${if (merged) MERGED_STATIC_SPECULAR else STATIC_SPECULAR}
      float specularAlpha = specular * specularIntensity * edge;
      float shadowAlpha = edgeShadow.a * edge;
      float alpha = specularAlpha + shadowAlpha * (1.0 - specularAlpha);
      vec3 color = vec3(specularAlpha) + edgeShadow.rgb * shadowAlpha * (1.0 - specularAlpha);
      if (highlightBand > 0.0) {
        // Top and bottom edges get full strength; left and right are scaled by rimHighlightSides.
        vec2 edgeNormal = safeNormalize(-gradient, vec2(0.0, -1.0));
        float weight = edgeNormal.y * edgeNormal.y + rimHighlightSides * edgeNormal.x * edgeNormal.x;
        float highlight = clamp(rimHighlightIntensity * highlightBand * weight, 0.0, 1.0);
        color = vec3(highlight) + color * (1.0 - highlight);
        alpha = highlight + alpha * (1.0 - highlight);
      }
      vec4 rim = alpha > 0.0 ? vec4(color, alpha) * coverage : vec4(0.0);
      return rim + outline * (1.0 - rim.a);
    }
  """

  private const val STATIC_SPECULAR = """      vec2 lightDirection2D = safeNormalize(lightPosition - localCoord, vec2(0.0, -1.0));
      vec3 lightDirection = normalize(vec3(lightDirection2D, 1.0));
      float specularBase = max(dot(normal, lightDirection), 0.0);
      float specular = specularExponent == 0.0 ? 1.0 : pow(specularBase, specularExponent);"""

  // Each member's specular from its own static light, weighted by its share of the
  // field, so a highlight stays on its member and blends across a bridge like member colours do.
  private const val MERGED_STATIC_SPECULAR = """      vec4 lightWeights = memberWeights(localCoord);
      float specular = 0.0;
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        if (lightWeights[i] <= 0.0) continue;
        vec2 lightDirection2D = safeNormalize(memberStaticLightPositions[i] - localCoord, vec2(0.0, -1.0));
        vec3 lightDirection = normalize(vec3(lightDirection2D, 1.0));
        float specularBase = max(dot(normal, lightDirection), 0.0);
        specular += lightWeights[i] * (specularExponent == 0.0 ? 1.0 : pow(specularBase, specularExponent));
      }"""

  // sdfGradient clamps standalone samples to the material, which collapses the normal outside a
  // straight edge, where the outline draws, so the outline samples its own unclamped direction.
  private const val OUTLINE_GRADIENT = """
    vec2 outlineGradient(vec2 localCoord) {
      float left = materialSdf(localCoord - vec2(sampleStep, 0.0));
      float right = materialSdf(localCoord + vec2(sampleStep, 0.0));
      float up = materialSdf(localCoord - vec2(0.0, sampleStep));
      float down = materialSdf(localCoord + vec2(0.0, sampleStep));
      return vec2(right - left, down - up);
    }
"""

  /** Fills the source with each merged member's background colour, blended across bridges. */
  fun buildMergedBackground(
    continuous: Boolean = false,
    overlapping: Boolean = false,
    curvature: Boolean = false,
  ): String = """
    uniform float2 materialOrigin;
    layout(color) uniform vec4 memberBackground0;
    layout(color) uniform vec4 memberBackground1;
    layout(color) uniform vec4 memberBackground2;
    layout(color) uniform vec4 memberBackground3;

    ${sdfShapeHelpers(continuous, overlapping, curvature, merged = true)}
    ${mergedFieldHelpers(continuous, overlapping, curvature)}

    vec4 main(vec2 coord) {
      vec4 color = blendMemberColors(
        memberWeights(coord - materialOrigin),
        memberBackground0,
        memberBackground1,
        memberBackground2,
        memberBackground3
      );
      return vec4(color.rgb * color.a, color.a);
    }
  """

  private fun sdfHelpers(continuous: Boolean, overlapping: Boolean, curvature: Boolean, merged: Boolean): String = """
    ${sdfShapeHelpers(continuous, overlapping, curvature, merged)}

    ${sdfGradientHelpers(continuous, overlapping, curvature, merged)}
  """

  // A surface covering its node-bound edges extends coverage past the material by a fixed outset
  // where its silhouette lies on the material rectangle (#1775). The outset fades out as a corner
  // curves away, reaching the shape's own coverage half a physical pixel from the rectangle, where
  // the outermost pixel's centre leaves the shape, so no pixel outside the shape gains any (#1785).
  // It is a constant, not a uniform, and every other surface still compiles the original programs.
  // The rim reads the same fade behind a uniform instead, raising coverage only inside the shape.
  private fun coverage(sd: String, outset: Boolean): String {
    val shape = "shapeCoverage($sd, sampleStep * 0.5)"
    if (!outset) return shape
    return "mix($shape, shapeCoverage($sd - $GLASS_EDGE_COVERAGE_OUTSET_SKSL, sampleStep * 0.5), " +
      "${onMaterialRectangle(sd)})"
  }

  private fun nodeBoundOutlineCoverage(): String = """
        float outlineCoverage = shapeCoverage(sd - edgeOutlineWidth, sampleStep * 0.5);
        // Center the outline's outer coverage ramp on its edge at node-bound straight sides.
        if (coversNodeBoundEdges > 0.5 && sd >= 0.0) {
          float rectOutlineCoverage = shapeCoverage(sd - edgeOutlineWidth - outlinePixelWidth * 0.5, outlinePixelWidth);
          outlineCoverage = mix(outlineCoverage, rectOutlineCoverage, ${onMaterialRectangle("sd")});
        }"""

  /** 1 where the silhouette lies on the material rectangle, fading to 0 as a corner curves away. */
  private fun onMaterialRectangle(sd: String): String =
    "clamp(1.0 - ($sd - sdRectangle(localCoord, materialSize)) / max(sampleStep * 0.25, 0.0001), 0.0, 1.0)"

  private enum class SampleClamp { Sample, Material, Capture }

  private fun captureBoundsUniform(outset: Boolean): String = if (outset) "\n    uniform vec4 captureBounds;" else ""

  private fun refractionClamp(outset: Boolean): String =
    clampSampleExpression(if (outset) SampleClamp.Capture else SampleClamp.Sample)

  // A surface covering its node-bound edges is presented cropped to its material, and clips above
  // it, such as a window edge, crop it too, so the tap blur's input ends at the material: a tap
  // past it reads transparency. Clamping taps to the material repeats its edge, as the native
  // blur's clamp does. Refraction keeps the captured layer's reach instead, as on other surfaces,
  // whose sample is that layer: a surface that refracts outwards, such as a concave one, reads
  // the layer's padding where it has any, and never the margin added around the layer.
  private fun clampSampleExpression(clamp: SampleClamp): String = when (clamp) {
    SampleClamp.Material ->
      "clamp(coord, max(vec2(0.5), materialOrigin + vec2(0.5)), " +
        "max(max(vec2(0.5), materialOrigin + vec2(0.5)), " +
        "min(sampleSize - vec2(0.5), materialOrigin + materialSize - vec2(0.5))))"
    SampleClamp.Capture ->
      "clamp(coord, captureBounds.xy + vec2(0.5), max(captureBounds.xy + vec2(0.5), captureBounds.zw - vec2(0.5)))"
    SampleClamp.Sample -> "clamp(coord, vec2(0.5), sampleSize - vec2(0.5))"
  }

  private fun sdfShapeHelpers(continuous: Boolean, overlapping: Boolean, curvature: Boolean, merged: Boolean): String {
    if (curvature) {
      // Curvature helpers normalize distance and gradient with `safeNormalize`, so it comes before
      // them. A merged curvature field's members carry their own corners, so its shape helpers are
      // emitted with the merged field; a single surface's SDF reads the global corner uniforms.
      return """
    float shapeCoverage(float sd, float pixelWidth) {
      // Pixel coverage is independent of the authored optical edge softness and density.
      // sampleStep is two physical pixels expressed in the current working coordinates.
      // Keep the transition inside the existing silhouette, including caller-applied clips.
      return clamp(-sd / max(pixelWidth, 0.0001), 0.0, 1.0);
    }

    float smootherstep(float x) {
      float t = clamp(x, 0.0, 1.0);
      return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    float sdRectangle(vec2 localCoord, vec2 size) {
      vec2 halfSize = size * 0.5;
      vec2 edgeDistance = abs(localCoord - halfSize) - halfSize;
      float outside = length(max(edgeDistance, 0.0));
      float inside = min(max(edgeDistance.x, edgeDistance.y), 0.0);
      return outside + inside;
    }

    vec2 safeNormalize(vec2 value, vec2 fallback) {
      float len = length(value);
      return len > 0.0001 ? value / len : fallback;
    }

    ${if (merged) "" else curvatureSdRoundedRect(overlapping)}
  """
    }
    return """
    float shapeCoverage(float sd, float pixelWidth) {
      // Pixel coverage is independent of the authored optical edge softness and density.
      // sampleStep is two physical pixels expressed in the current working coordinates.
      // Keep the transition inside the existing silhouette, including caller-applied clips.
      return clamp(-sd / max(pixelWidth, 0.0001), 0.0, 1.0);
    }

    float smootherstep(float x) {
      float t = clamp(x, 0.0, 1.0);
      return t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    float sdRectangle(vec2 localCoord, vec2 size) {
      vec2 halfSize = size * 0.5;
      vec2 edgeDistance = abs(localCoord - halfSize) - halfSize;
      float outside = length(max(edgeDistance, 0.0));
      float inside = min(max(edgeDistance.x, edgeDistance.y), 0.0);
      return outside + inside;
    }

    ${when {
      overlapping -> OVERLAPPING_SD_ROUNDED_RECT
      continuous -> CONTINUOUS_SD_ROUNDED_RECT
      else -> CIRCULAR_SD_ROUNDED_RECT
    }}

    vec2 safeNormalize(vec2 value, vec2 fallback) {
      float len = length(value);
      return len > 0.0001 ? value / len : fallback;
    }
  """
  }

  private fun sdfGradientHelpers(continuous: Boolean, overlapping: Boolean, curvature: Boolean, merged: Boolean): String = """
    vec4 reversedSmootherstep(vec4 t) {
      t = clamp(t, 0.0, 1.0);
      return vec4(1.0) - t * t * t * (t * (t * 6.0 - 15.0) + 10.0);
    }

    vec2 gradSdRectangle(vec2 localCoord, vec2 size, float blendWidth) {
      vec4 edgeDistance = vec4(
        -localCoord.x,
        localCoord.x - size.x,
        -localCoord.y,
        localCoord.y - size.y
      );
      float maxDistance = max(
        max(edgeDistance.x, edgeDistance.y),
        max(edgeDistance.z, edgeDistance.w)
      );
      vec4 weights = reversedSmootherstep(
        (vec4(maxDistance) - edgeDistance) / blendWidth
      );
      float totalWeight = dot(weights, vec4(1.0));
      return vec2(weights.y - weights.x, weights.w - weights.z) /
        max(totalWeight, 0.0001);
    }

    ${when {
    curvature && !merged -> curvatureGradientHelpers()
    curvature -> ""
    continuous -> continuousGradient(overlapping)
    else -> CIRCULAR_GRAD_SD_ROUNDED_RECT
  }}

  """

  private fun surfaceAndDisplacementHelpers(merged: Boolean, continuous: Boolean, overlapping: Boolean, curvature: Boolean): String = """
    ${if (curvature && merged) curvatureMemberStandaloneGradients() + "\n    " else ""}float circleMap(float x) {
      return 1.0 - sqrt(max(0.0, 1.0 - x * x));
    }

    float squircleMap(float t) {
      return 1.0 - smootherstep(t * sqrt(t));
    }

    float evaluateProfile(float t) {
      float x = 1.0 - clamp(t, 0.0, 1.0);
      if (surfaceProfile == 1) {
        return squircleMap(t);
      } else if (surfaceProfile == 2) {
        return -circleMap(x);
      } else if (surfaceProfile == 3) {
        float convex = circleMap(x);
        float concave = -circleMap(x);
        float blend = smootherstep(clamp(t / 0.7, 0.0, 1.0));
        return mix(convex, concave, blend);
      }
      return circleMap(x);
    }

    float opticalFieldWeight(vec2 size, float height) {
      float shortestSide = max(min(size.x, size.y), 0.0001);
      float aspectRatio = max(size.x, size.y) / shortestSide;
      float elongation = smootherstep(clamp((aspectRatio - 1.5) / 1.5, 0.0, 1.0));
      float overlap = smootherstep(clamp((height / (shortestSide * 0.5) - 0.75) / 0.25, 0.0, 1.0));
      return elongation * overlap;
    }

    float opticalFieldWeight() { return opticalFieldWeight(materialSize, refractionHeight); }

    vec2 normalizedMaterialCoord(vec2 localCoord, vec2 size) {
      vec2 halfSize = max(size * 0.5, vec2(0.0001));
      return (localCoord - halfSize) / halfSize;
    }

    float domeDistance(vec2 localCoord, vec2 size, float height) {
      vec2 normalized = normalizedMaterialCoord(localCoord, size);
      vec2 squared = normalized * normalized;
      float radius = sqrt(clamp(squared.x + squared.y - squared.x * squared.y, 0.0, 1.0));
      return max((1.0 - radius) * height, 0.0);
    }

    float opticalDistance(vec2 p, float sd, float weight, vec2 size, float height) {
      float edge = max(-sd, 0.0);
      if (weight <= 0.0) return edge;
      return mix(edge, domeDistance(p, size, height), weight);
    }

    float opticalDistanceFromSignedDistance(vec2 p, float sd, float weight) {
      return opticalDistance(p, sd, weight, materialSize, refractionHeight);
    }

    float surfaceHeightFromDistance(float distance, float height) {
      float zone = max(height, 0.0001);
      return evaluateProfile(clamp(distance / zone, 0.0, 1.0)) * zone;
    }

    float surfaceHeightFromOpticalDistance(float distance) {
      return surfaceHeightFromDistance(distance, refractionHeight);
    }

    ${rectSurfaceHeightHelper(merged, continuous, curvature)}

    float surfaceHeight(vec2 p, float weight) {
      if (weight >= 1.0) return surfaceHeightFromOpticalDistance(domeDistance(p, materialSize, refractionHeight));
      float sd = ${if (merged) "shapeSd(p)" else "sdRoundedRect(p, materialSize, cornerRadii${ifContinuous(continuous, ", cornerExponents")})"};
      return surfaceHeightFromOpticalDistance(opticalDistanceFromSignedDistance(p, sd, weight));
    }

    float surfaceHeightNormFromOpticalDistance(float distance) {
      return clamp(surfaceHeightFromOpticalDistance(distance) / max(refractionHeight, 0.0001), -1.0, 1.0);
    }

    ${rectOpticalGradientHelper(merged, continuous, curvature)}

${if (sharesFieldGradient(merged, continuous)) SHARED_SHAPE_GRADIENT else ""}    vec2 opticalSurfaceGradient(vec2 p, float weight${sharedGradientArgument(merged, continuous, declaration = true)}) {
      return ${if (sharesFieldGradient(merged, continuous)) "sharedShapeGradient(p, fieldGradient)" else if (merged) "shapeGradient(p)" else "rectOpticalGradient(p, materialSize, cornerRadii, ${ifContinuous(continuous, "cornerExponents, ")}refractionHeight, weight)"};
    }

    float refractionFoldEnvelope(float opticalDistance, float height) {
      float foldWidth = max(
        edgeRefractionWidth >= 0.0 ? edgeRefractionWidth : height, sampleStep
      );
      float foldT = clamp(opticalDistance / foldWidth, 0.0, 1.0);
      float foldRise = smootherstep(clamp(foldT / 0.2, 0.0, 1.0));
      float foldFall = 1.0 - smootherstep(clamp((foldT - 0.25) / 0.35, 0.0, 1.0));
      return foldRise * foldFall;
    }

    float foldedRefractionHeightNorm(float heightNorm, float opticalDistance, float height) {
      if (refractionFoldStrength <= 0.0) return heightNorm;
      float foldEnvelope = refractionFoldEnvelope(opticalDistance, height);
      float foldWeight = clamp(refractionFoldStrength * foldEnvelope, 0.0, 1.0);
      // Reverse the sampling derivative without reversing displacement through zero.
      float foldDirection = edgeRefractionWidth < 0.0 && surfaceProfile == 2 ? -1.0 : 1.0;
      float foldTarget = foldDirection * abs(heightNorm) * 0.02;
      return mix(heightNorm, foldTarget, foldWeight);
    }

    ${when {
    curvature && !merged -> CURVATURE_EDGE_REFRACTION_GRADIENT
    curvature -> ""
    overlapping -> OVERLAPPING_EDGE_REFRACTION_GRADIENT
    continuous -> CONTINUOUS_EDGE_REFRACTION_GRADIENT
    else -> CIRCULAR_EDGE_REFRACTION_GRADIENT
  }}

    ${if (merged) mergedRefractionGradient(continuous) else ""}${evaluateRefraction(merged, continuous, curvature)}${standaloneRefraction(merged, overlapping, curvature)}    vec2 refractionDisplacement(vec2 p, float heightNorm, float distance, float multiplier, float weight${sampleDisplacementArgument(merged, continuous, declaration = true)}) {
      vec2 mergedResult = evaluateRefraction(
        p, heightNorm, distance, multiplier, weight, materialSize, cornerRadii, ${ifContinuous(continuous, "cornerExponents, ")}refractionHeight, $merged${if (merged) ", w" else ""}${sharedGradientArgument(merged, continuous)}${if (curvature && merged) ", 0" else ""}
      );
      ${if (merged) {
    """
      sampleDisplacement = mergedResult;
      if (dot(memberStandaloneWeights, vec4(1.0)) <= 0.0) return mergedResult;
      vec4 shares = w * memberStandaloneWeights;
      vec2 result = mergedResult;
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        if (shares[i] <= 0.0) continue;
        vec4 rect = memberRects[i];
        vec2 size = max(memberLayoutRects[i].zw, vec2($MIN_GLASS_RENDER_VALUE_SKSL));
        vec2 scale = max(rect.zw / size, vec2($MIN_GLASS_RENDER_VALUE_SKSL));
        // Continue each standalone profile from its boundary into the emerging bridge.
        vec2 local = clamp((p - rect.xy) / scale, vec2(0.0), size);
        vec4 radii = memberRadii[i] / min(scale.x, scale.y);
${ifContinuous(continuous, "        vec4 exponents = memberCornerExponents[i];\n")}        float field = opticalFieldWeight(size, refractionHeight);
        float sd = ${if (curvature) "memberSdLocal(i, local, size, radii)" else "sdRoundedRect(local, size, radii${ifContinuous(continuous, ", exponents")})"};
        float optical = opticalDistance(local, sd, field, size, refractionHeight);
        float height = surfaceHeightNormFromOpticalDistance(optical);
        vec2 standalone = ${if (overlapping && !curvature) "evaluateStandaloneRefraction" else "evaluateRefraction"}(
          local, height, edgeRefractionWidth >= 0.0 ? max(-sd, 0.0) : optical,
          multiplier, field, size, radii, ${ifContinuous(continuous, "exponents, ")}refractionHeight, false${if (overlapping && !curvature) "" else ", w${sharedGradientArgument(merged, continuous)}"}${if (curvature) ", i" else ""}
        );
        // Sampling reads through the press transform, so it keeps the unpressed displacement.
        sampleDisplacement += shares[i] * (standalone - mergedResult);
        // Coverage tests the pressed shape, where the press maps q + d(q) to p + scale * d(q).
        result += shares[i] * (standalone * scale - mergedResult);
      }
      return result;
      """
  } else {
    "return mergedResult;"
  }}
    }
  """

  private fun evaluateRefraction(
    merged: Boolean,
    continuous: Boolean,
    curvature: Boolean = false,
    name: String = "evaluateRefraction",
  ): String {
    val edgeGradientCall = when {
      curvature && merged -> "memberEdgeRefractionGradient(member, localCoord, size, radii)"
      continuous -> "edgeRefractionGradient(localCoord, size, radii, exponents)"
      else -> "edgeRefractionGradient(localCoord, size, radii)"
    }
    val opticalGradientCall = when {
      curvature && merged -> "memberRectOpticalGradient(member, localCoord, size, radii, height, fieldWeight)"
      continuous -> "rectOpticalGradient(localCoord, size, radii, exponents, height, fieldWeight)"
      else -> "rectOpticalGradient(localCoord, size, radii, height, fieldWeight)"
    }
    return """vec2 $name(
      vec2 localCoord,
      float heightNorm,
      float opticalDistance,
      float refractionMultiplier,
      float fieldWeight,
      vec2 size,
      vec4 radii,
      ${ifContinuous(continuous, "vec4 exponents,\n      ")}float height,
      bool mergedField${if (merged) ",\n      vec4 w" else ""}${sharedGradientArgument(merged, continuous, declaration = true)}${if (curvature && merged) ",\n      int member" else ""}
    ) {
      float effectiveRefractionStrength =
        clamp(refractionStrength * refractionMultiplier, 0.0, 1.0);
      if (edgeRefractionWidth >= 0.0) {
        if (edgeRefractionWidth <= 0.0 || opticalDistance >= edgeRefractionWidth) return vec2(0.0);
        float t = clamp(opticalDistance / edgeRefractionWidth, 0.0, 1.0);
        float cutoff = max(1.0 - t * t, 0.0);
        // Empirical Clear fit: rapid boundary decay with a smooth finite-width cutoff.
        float profile = exp(-t / 0.225) * cutoff * cutoff;
        float magnitude = foldedRefractionHeightNorm(profile, opticalDistance, height) * min(
          effectiveRefractionStrength * refractionScale,
          ${if (merged) "mergedField ? mergeMaxDisplacement(w) : min(size.x, size.y) * 0.5" else "min(size.x, size.y) * 0.5"}
        );
        ${if (merged) {
      """vec2 gradient;
        if (mergedField) {
          gradient = ${if (sharesFieldGradient(merged, continuous)) "sharedShapeGradient(localCoord, fieldGradient)" else "shapeRefractionGradient(localCoord)"};
          magnitude *= shapeThicknessWeight(localCoord, gradient);
        } else {
          gradient = $edgeGradientCall;
        }
        """
    } else {
      "vec2 gradient = $edgeGradientCall;\n        "
    }}
        float gradientLength = length(gradient);
        float centerFade = smootherstep(clamp(gradientLength / 0.5, 0.0, 1.0));
        return -gradient / max(gradientLength, 0.0001) * centerFade * magnitude;
      }
      float effectiveHeightNorm =
        foldedRefractionHeightNorm(heightNorm, opticalDistance, height);
      float displacementMagnitude =
        effectiveHeightNorm * effectiveRefractionStrength * refractionScale;
      vec2 opticalGradient = ${if (merged) "mergedField ? ${if (sharesFieldGradient(merged, continuous)) "sharedShapeGradient(localCoord, fieldGradient)" else "shapeGradient(localCoord)"} :" else ""}
        $opticalGradientCall;
      vec2 displacementGradient = opticalGradient;
      if (fieldWeight < 1.0) {
        float gradientLength = length(opticalGradient);
        float centerFade = smootherstep(clamp(gradientLength / 0.5, 0.0, 1.0));
        vec2 normalizedGradient =
          opticalGradient / max(gradientLength, 0.0001) * centerFade;
        displacementGradient = mix(normalizedGradient, opticalGradient, fieldWeight);
      }
      return -displacementGradient * displacementMagnitude;
    }
"""
  }

  /**
   * A continuous merged field's standalone member refraction: [evaluateRefraction] without the
   * merged-field branches, which a member never takes. Each of the four unrolled member calls would
   * otherwise expand them, and the two-corner continuous distance leaves no room for that within
   * Android 15's program size limit (#1749).
   */
  private fun standaloneRefraction(merged: Boolean, overlapping: Boolean, curvature: Boolean = false): String =
    if (merged && overlapping && !curvature) "    " + evaluateRefraction(merged = false, continuous = true, name = "evaluateStandaloneRefraction") else ""

  // A merged field's height depends only on its distance, so its gradient is the height's slope
  // across one sample step times the field's exact gradient, instead of four field samples.
  private const val MERGED_FIELD_SURFACE_GRADIENT = """
    vec2 mergedFieldSurfaceGradient(vec2 localCoord, float sd, inout vec3 fieldGradient) {
      float distance = max(-sd, 0.0);
      float lower = max(distance - sampleStep, 0.0);
      float slope = (surfaceHeightFromOpticalDistance(distance + sampleStep) - surfaceHeightFromOpticalDistance(lower)) /
        max(distance + sampleStep - lower, 0.0001);
      return -slope * sharedShapeGradient(localCoord, fieldGradient);
    }
"""

  private fun opticalHelpers(merged: Boolean, continuous: Boolean, curvature: Boolean): String {
    val memberSdCall = if (curvature) {
      "memberSdLocal(i, local, size, radii)"
    } else {
      "sdRoundedRect(local, size, radii${ifContinuous(continuous, ", exponents")})"
    }
    val memberOpticalGradientCall = if (curvature) {
      "memberRectOpticalGradient(i, local, size, radii, height, field)"
    } else {
      "rectOpticalGradient(local, size, radii, ${ifContinuous(continuous, "exponents, ")}height, field)"
    }
    fun memberSurfaceHeightCall(coord: String): String = if (curvature) {
      "memberRectSurfaceHeight(i, $coord, size, radii, height, field)"
    } else {
      "rectSurfaceHeight($coord, size, radii, ${ifContinuous(continuous, "exponents, ")}height, field)"
    }
    return """
    vec2 surfaceGradient(vec2 localCoord, float fieldWeight) {
      float left = surfaceHeight(
        clampMaterial(localCoord - vec2(sampleStep, 0.0)),
        fieldWeight
      );
      float right = surfaceHeight(
        clampMaterial(localCoord + vec2(sampleStep, 0.0)),
        fieldWeight
      );
      float up = surfaceHeight(
        clampMaterial(localCoord - vec2(0.0, sampleStep)),
        fieldWeight
      );
      float down = surfaceHeight(
        clampMaterial(localCoord + vec2(0.0, sampleStep)),
        fieldWeight
      );
      return vec2(right - left, down - up) * (0.5 / max(sampleStep, 0.0001));
    }

${if (merged && !continuous) MERGED_FIELD_SURFACE_GRADIENT else ""}    vec2 mergedSurfaceLightingGradient(vec2 localCoord, float sd, float fieldWeight${sharedGradientArgument(merged, continuous, declaration = true)}) {
      if (surfaceProfile == 1) {
        float refractionZone = max(refractionHeight, 0.0001);
        float opticalDistance = opticalDistanceFromSignedDistance(localCoord, sd, fieldWeight);
        float t = clamp(opticalDistance / refractionZone, 0.0, 1.0);
        float lightingSlope = 2.0 * (1.0 - smootherstep(t));
        return opticalSurfaceGradient(localCoord, fieldWeight${sharedGradientArgument(merged, continuous)}) * lightingSlope;
      }${if (continuous) "" else FLAT_INTERIOR_LIGHTING_GRADIENT}
      return ${if (merged && !continuous) "mergedFieldSurfaceGradient(localCoord, sd, fieldGradient)" else "surfaceGradient(localCoord, fieldWeight)"};
    }

    vec2 surfaceLightingGradient(vec2 p, float sd, float weight${if (merged) ", vec4 w" else ""}${sharedGradientArgument(merged, continuous, declaration = true)}) {
      vec2 result = mergedSurfaceLightingGradient(p, sd, weight${sharedGradientArgument(merged, continuous)});
      ${if (merged) {
      """
      if (dot(memberStandaloneWeights, vec4(1.0)) <= 0.0) return result;
      vec4 shares = w * memberStandaloneWeights;
      vec2 blended = result;
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        if (shares[i] <= 0.0) continue;
        vec4 rect = memberRects[i];
        vec2 size = max(memberLayoutRects[i].zw, vec2($MIN_GLASS_RENDER_VALUE_SKSL));
        vec2 scale = max(rect.zw / size, vec2($MIN_GLASS_RENDER_VALUE_SKSL));
        vec2 local = clamp((p - rect.xy) / scale, vec2(0.0), size);
        vec4 radii = memberRadii[i] / min(scale.x, scale.y);
${ifContinuous(continuous, "        vec4 exponents = memberCornerExponents[i];\n")}        float height = refractionHeight;
        float field = opticalFieldWeight(size, height);
        vec2 standalone;
        if (surfaceProfile == 1) {
          float sd = $memberSdCall;
          float distance = opticalDistance(local, sd, field, size, height);
          float slope = 2.0 * (1.0 - smootherstep(clamp(distance / max(height, 0.0001), 0.0, 1.0)));
          standalone = $memberOpticalGradientCall * slope;
        } else {
          vec2 dx = vec2(sampleStep, 0.0);
          vec2 dy = vec2(0.0, sampleStep);
          standalone = vec2(
            ${memberSurfaceHeightCall("clamp(local + dx, vec2(0.0), size)")} -
              ${memberSurfaceHeightCall("clamp(local - dx, vec2(0.0), size)")},
            ${memberSurfaceHeightCall("clamp(local + dy, vec2(0.0), size)")} -
              ${memberSurfaceHeightCall("clamp(local - dy, vec2(0.0), size)")}
          ) * (0.5 / max(sampleStep, 0.0001));
        }
        blended += shares[i] * (standalone - result);
      }
      return blended;
      """
    } else {
      "return result;"
    }}
    }

    vec3 unpremultiply(vec4 color) {
      return color.a > 0.0001 ? color.rgb / color.a : vec3(0.0);
    }

    vec3 applyAmbient(vec3 color, float ambient) {
      // Bound generated SDR highlights before coverage/alpha, while preserving the existing
      // response of colour-managed tints with legitimate extended-range components.
      bool inputIsSdr = min(color.r, min(color.g, color.b)) >= 0.0 &&
        max(color.r, max(color.g, color.b)) <= 1.0;
      vec3 litColor = color * ambient;
      return inputIsSdr ? clamp(litColor, 0.0, 1.0) : litColor;
    }

    vec4 premultiply(vec3 color, float alpha) {
      return vec4(color * alpha, alpha);
    }

    float luma(vec3 color) {
      return dot(color, vec3(0.299, 0.587, 0.114));
    }

    vec3 sampleChromaSimple(
      vec2 coord,
      vec2 chromaOffset,
      vec4 centerSample
    ) {
      if (length(chromaOffset) < 0.0001) return unpremultiply(centerSample);
      vec3 forward = unpremultiply(sampleDepth(coord + chromaOffset));
      vec3 backward = unpremultiply(sampleDepth(coord - chromaOffset));
      vec3 centerStraight = unpremultiply(centerSample);
      return vec3(forward.r, centerStraight.g, backward.b);
    }

    vec3 sampleChromaFull(
      vec2 coord,
      vec2 chromaOffset,
      vec4 centerSample
    ) {
      if (length(chromaOffset) < 0.0001) return unpremultiply(centerSample);
      vec3 red = unpremultiply(sampleDepth(coord + chromaOffset));
      vec3 orange =
        unpremultiply(sampleDepth(coord + chromaOffset * (2.0 / 3.0)));
      vec3 yellow =
        unpremultiply(sampleDepth(coord + chromaOffset * (1.0 / 3.0)));
      vec3 green = unpremultiply(centerSample);
      vec3 cyan =
        unpremultiply(sampleDepth(coord - chromaOffset * (1.0 / 3.0)));
      vec3 blue =
        unpremultiply(sampleDepth(coord - chromaOffset * (2.0 / 3.0)));
      vec3 purple = unpremultiply(sampleDepth(coord - chromaOffset));
      return vec3(
        red.r / 3.5 + orange.r / 3.5 + yellow.r / 3.5 + purple.r / 7.0,
        orange.g / 7.0 + yellow.g / 3.5 + green.g / 3.5 + cyan.g / 3.5,
        cyan.b / 3.0 + blue.b / 3.0 + purple.b / 3.0
      );
    }

    vec3 sampleChroma(
      vec2 coord,
      vec2 chromaOffset,
      vec4 centerSample
    ) {
      if (chromaticAberrationMode == 1) {
        return sampleChromaFull(coord, chromaOffset, centerSample);
      }
      return sampleChromaSimple(coord, chromaOffset, centerSample);
    }

    vec3 computeContentNormal(vec2 coord, vec4 centerSample) {
      float center = luma(unpremultiply(centerSample));
      float right = luma(
        unpremultiply(sampleDepth(coord + vec2(sampleStep, 0.0)))
      );
      float down = luma(
        unpremultiply(sampleDepth(coord + vec2(0.0, sampleStep)))
      );
      vec2 gradient =
        vec2(right - center, down - center) / max(sampleStep, 0.0001);
      return normalize(vec3(gradient, 1.0));
    }

    vec3 applyColorGrading(vec3 color, float appliedWhitePoint) {
      if (chromaMultiplier != 1.0) {
        vec3 linearColor = toLinearSrgb(color);
        float luminance = dot(linearColor, vec3(0.2126, 0.7152, 0.0722));
        float chromaScale = chromaMultiplier;
        if (chromaMultiplier > 1.0) {
          bool sourceIsInSrgbGamut =
            min(linearColor.r, min(linearColor.g, linearColor.b)) >= 0.0 &&
              max(linearColor.r, max(linearColor.g, linearColor.b)) <= 1.0;
          if (sourceIsInSrgbGamut) {
            vec3 delta = linearColor - vec3(luminance);
            if (delta.r > 0.0) chromaScale = min(chromaScale, (1.0 - luminance) / delta.r);
            if (delta.r < 0.0) chromaScale = min(chromaScale, -luminance / delta.r);
            if (delta.g > 0.0) chromaScale = min(chromaScale, (1.0 - luminance) / delta.g);
            if (delta.g < 0.0) chromaScale = min(chromaScale, -luminance / delta.g);
            if (delta.b > 0.0) chromaScale = min(chromaScale, (1.0 - luminance) / delta.b);
            if (delta.b < 0.0) chromaScale = min(chromaScale, -luminance / delta.b);
            chromaScale = max(1.0, chromaScale);
          } else {
            chromaScale = 1.0;
          }
        }
        color = fromLinearSrgb(mix(vec3(luminance), linearColor, chromaScale));
      }
      if (appliedWhitePoint != 0.0) {
        vec3 target = appliedWhitePoint > 0.0 ? vec3(1.0) : vec3(0.0);
        color = mix(color, target, abs(appliedWhitePoint));
      }
      if (contrast != 0.0) {
        color = clamp((color - 0.5) * (1.0 + contrast) + 0.5, 0.0, 1.0);
      }
      return color;
    }
  """
  }

  // A merged field samples through each pressed member's press transform (mergedSampleOffset), with
  // the unpressed refraction displacement; coverage keeps the pressed-space displacement.
  private fun mergedSampleDeclarations(merged: Boolean, continuous: Boolean, sampling: Boolean = true): String = when {
    !merged -> ""
    sampling -> "vec2 sampleOffset = mergedSampleOffset(localCoord, w);\n      vec2 sampleDisplacement;\n      "
    else -> "vec2 sampleDisplacement;\n      "
  } + if (sharesFieldGradient(merged, continuous)) "vec3 fieldGradient = vec3(0.0);\n      " else ""

  private fun sampleDisplacementArgument(merged: Boolean, continuous: Boolean, declaration: Boolean = false): String = when {
    !merged -> ""
    declaration -> ", vec4 w, out vec2 sampleDisplacement"
    else -> ", w, sampleDisplacement"
  } + sharedGradientArgument(merged, continuous, declaration)

  /**
   * Circular merged fields compute their exact gradient at most once per fragment: refraction and
   * lighting read it at the same coordinate, through [SHARED_SHAPE_GRADIENT]'s cache.
   */
  private fun sharesFieldGradient(merged: Boolean, continuous: Boolean): Boolean = merged && !continuous

  private fun sharedGradientArgument(merged: Boolean, continuous: Boolean, declaration: Boolean = false): String = when {
    !sharesFieldGradient(merged, continuous) -> ""
    declaration -> ", inout vec3 fieldGradient"
    else -> ", fieldGradient"
  }

  private fun sampledDisplacement(merged: Boolean): String = if (merged) "sampleDisplacement" else "displacement"

  private fun refractedSample(merged: Boolean): String =
    if (merged) "coord + sampleOffset + sampleDisplacement" else "coord + displacement"

  private fun unrefractedSample(merged: Boolean): String = if (merged) "coord + sampleOffset" else "coord"

  private fun shapeSd(merged: Boolean, coord: String, continuous: Boolean): String =
    if (merged) "shapeSd($coord)" else "sdRoundedRect($coord, materialSize, cornerRadii${ifContinuous(continuous, ", cornerExponents")})"

  // Chroma is strongest at a member's corners, so merged fields weight by the nearest member.
  private fun cornerWeight(merged: Boolean): String = if (merged) {
    "memberCornerWeight(localCoord, w)"
  } else {
    "abs(\n        (centeredCoord.x * centeredCoord.y) / max(halfSize.x * halfSize.y, 0.001)\n      )"
  }

  // The merged response uses the SDF; member-local standalone optics fade into it before bridging.
  private fun fieldWeight(merged: Boolean): String =
    if (merged) "0.0" else "opticalFieldWeight()"

  // The container contains the merged field, so merged gradients sample without clamping.
  private fun clampMaterial(merged: Boolean, coord: String): String =
    if (merged) coord else "clampMaterial($coord)"

  // Continuous fields take a central difference over half the refraction width, which also smooths
  // the direction where it turns across a bridge's saddle; circular fields take the exact gradient.
  private fun mergedRefractionGradient(continuous: Boolean): String = if (continuous) {
    """vec2 shapeRefractionGradient(vec2 localCoord) {
      return shapeGradientOver(localCoord, max(sampleStep, edgeRefractionWidth * 0.5));
    }
""" + MERGED_THICKNESS_WEIGHT
  } else {
    MERGED_THICKNESS_WEIGHT
  }

  // z marks a computed gradient; refraction and lighting both read the field's at localCoord.
  private const val SHARED_SHAPE_GRADIENT = """    vec2 sharedShapeGradient(vec2 localCoord, inout vec3 fieldGradient) {
      if (fieldGradient.z == 0.0) fieldGradient = vec3(shapeGradient(localCoord), 1.0);
      return fieldGradient.xy;
    }

"""

  private const val MERGED_THICKNESS_WEIGHT = """
    // 1 where the glass is at least a refraction width deep along the inward normal, falling to 0
    // where a thin bridge would carry the sample across to its opposite edge.
    float shapeThicknessWeight(vec2 localCoord, vec2 gradient) {
      float width = max(edgeRefractionWidth, 0.0001);
      vec2 inward = -safeNormalize(gradient, vec2(0.0));
      float depthAhead = -shapeSd(localCoord + inward * width);
      return smootherstep(clamp(depthAhead / width, 0.0, 1.0));
    }

    """

  private fun tintedColor(merged: Boolean): String = if (merged) {
    "vec4 mergedTint = blendMemberColors(w, memberTint0, memberTint1, memberTint2, memberTint3);\n" +
      "      vec3 tintedColor = mix(gradedColor, mergedTint.rgb, mergedTint.a);"
  } else {
    "vec3 tintedColor = mix(gradedColor, tintColor.rgb, tintColor.a);"
  }

  /** Returns [text] in continuous-corner sources and nothing in circular ones. */
  private fun ifContinuous(continuous: Boolean, text: String): String = if (continuous) text else ""

  /** Returns [text] in single-surface curvature sources and nothing elsewhere. */
  private fun ifCurvatureSingle(curvature: Boolean, merged: Boolean, text: String): String =
    if (curvature && !merged) text else ""

  // Circular fields only: the continuous merged programs are at the size Android 15's software
  // pipeline still draws, and the skip measured no gain there (#1766).
  private const val FAR_MEMBER_SKIP = """
        // A member is never nearer than its rectangle, and one at least its smoothing radius
        // beyond the running field leaves the smooth minimum unchanged.
        if (sdRectangle(localCoord - memberRects[i].xy, memberRects[i].zw) - d >= max(memberSmoothing[i], 0.0)) continue;"""

  private const val CIRCULAR_SD_ROUNDED_RECT = """float sdRoundedRect(vec2 localCoord, vec2 size, vec4 radii) {
      float sd = sdRectangle(localCoord, size);
      if (localCoord.x < radii.x && localCoord.y < radii.x) {
        sd = max(sd, length(localCoord - vec2(radii.x)) - radii.x);
      }
      if (localCoord.x > size.x - radii.y && localCoord.y < radii.y) {
        sd = max(sd, length(localCoord - vec2(size.x - radii.y, radii.y)) - radii.y);
      }
      if (localCoord.x > size.x - radii.z && localCoord.y > size.y - radii.z) {
        sd = max(
          sd,
          length(localCoord - vec2(size.x - radii.z, size.y - radii.z)) - radii.z
        );
      }
      if (localCoord.x < radii.w && localCoord.y > size.y - radii.w) {
        sd = max(sd, length(localCoord - vec2(radii.w, size.y - radii.w)) - radii.w);
      }
      return sd;
    }"""

  // Corner radii carry the fitted extents and exponents carry their superellipse exponents.
  private const val CONTINUOUS_CORNER_HELPERS = """// Corner radii are corner extents. An exponent above 2 makes a continuous (superellipse)
    // corner; 2 keeps the exact circular arc. delta is measured from the corner box's centre.
    float cornerNorm(vec2 delta, float extent, float exponent) {
      if (exponent <= 2.0) return length(delta) / max(extent, 0.0001);
      vec2 a = abs(delta) / max(extent, 0.0001);
      return pow(pow(a.x, exponent) + pow(a.y, exponent), 1.0 / exponent);
    }

    // The unnormalized outward normal direction at delta.
    vec2 cornerNormal(vec2 delta, float exponent) {
      if (exponent <= 2.0) return delta;
      vec2 a = abs(delta) / max(max(abs(delta.x), abs(delta.y)), 0.0001);
      return sign(delta) * pow(a, vec2(exponent - 1.0));
    }

    float roundedCornerSd(vec2 delta, float extent, float exponent) {
      if (exponent <= 2.0) return length(delta) - extent;
      vec2 a = abs(delta) / extent;
      float norm = pow(pow(a.x, exponent) + pow(a.y, exponent), 1.0 / exponent);
      vec2 g = pow(a / max(norm, 0.0001), vec2(exponent - 1.0));
      return (norm - 1.0) * extent / max(length(g), 0.0001);
    }

"""

  private const val CONTINUOUS_SD_ROUNDED_RECT = CONTINUOUS_CORNER_HELPERS + """    float sdRoundedRect(vec2 localCoord, vec2 size, vec4 radii, vec4 exponents) {
      float sd = sdRectangle(localCoord, size);
      // Normalized corner boxes are disjoint, so at most one corner applies.
      vec2 delta;
      float extent = 0.0;
      float exponent = 2.0;
      if (localCoord.x < radii.x && localCoord.y < radii.x) {
        delta = localCoord - vec2(radii.x);
        extent = radii.x;
        exponent = exponents.x;
      } else if (localCoord.x > size.x - radii.y && localCoord.y < radii.y) {
        delta = localCoord - vec2(size.x - radii.y, radii.y);
        extent = radii.y;
        exponent = exponents.y;
      } else if (localCoord.x > size.x - radii.z && localCoord.y > size.y - radii.z) {
        delta = localCoord - vec2(size.x - radii.z, size.y - radii.z);
        extent = radii.z;
        exponent = exponents.z;
      } else if (localCoord.x < radii.w && localCoord.y > size.y - radii.w) {
        delta = localCoord - vec2(radii.w, size.y - radii.w);
        extent = radii.w;
        exponent = exponents.w;
      } else {
        return sd;
      }
      return max(sd, roundedCornerSd(delta, extent, exponent));
    }"""

  private const val OVERLAPPING_SD_ROUNDED_RECT = CONTINUOUS_CORNER_HELPERS + """    // Corner k (0 or 1) of those whose boxes contain localCoord, as (delta, extent, exponent), or
    // zero. Adjacent boxes are disjoint and only diagonal boxes can overlap, so there are at most
    // two; the first is the one a single-corner search finds.
    vec4 containingCorner(vec2 localCoord, vec2 size, vec4 radii, vec4 exponents, int k) {
      vec4 first = vec4(0.0);
      vec4 second = vec4(0.0);
      bool bottomRight = localCoord.x > size.x - radii.z && localCoord.y > size.y - radii.z;
      bool bottomLeft = localCoord.x < radii.w && localCoord.y > size.y - radii.w;
      vec4 bottomRightCorner = vec4(localCoord - vec2(size.x - radii.z, size.y - radii.z), radii.z, exponents.z);
      vec4 bottomLeftCorner = vec4(localCoord - vec2(radii.w, size.y - radii.w), radii.w, exponents.w);
      if (localCoord.x < radii.x && localCoord.y < radii.x) {
        first = vec4(localCoord - vec2(radii.x), radii.x, exponents.x);
        if (bottomRight) second = bottomRightCorner;
      } else if (localCoord.x > size.x - radii.y && localCoord.y < radii.y) {
        first = vec4(localCoord - vec2(size.x - radii.y, radii.y), radii.y, exponents.y);
        if (bottomLeft) second = bottomLeftCorner;
      } else if (bottomRight) {
        first = bottomRightCorner;
      } else if (bottomLeft) {
        first = bottomLeftCorner;
      }
      return k == 0 ? first : second;
    }

    // Whether a diagonal pair of corner boxes can overlap: only then can a point be in two boxes.
    bool diagonalBoxesOverlap(vec2 size, vec4 radii) {
      float span = max(size.x, size.y);
      return radii.x + radii.z > span || radii.y + radii.w > span;
    }

    float sdRoundedRect(vec2 localCoord, vec2 size, vec4 radii, vec4 exponents) {
      float sd = sdRectangle(localCoord, size);
      for (int k = 0; k < 2; k++) {
        if (k == 1 && !diagonalBoxesOverlap(size, radii)) break;
        vec4 corner = containingCorner(localCoord, size, radii, exponents, k);
        if (corner.z <= 0.0) break;
        sd = max(sd, roundedCornerSd(corner.xy, corner.z, corner.w));
      }
      return sd;
    }"""

  private const val CIRCULAR_GRAD_SD_ROUNDED_RECT = """vec2 gradSdRoundedRect(vec2 localCoord, vec2 size, vec4 radii, float blendWidth) {
      vec2 rectangleGradient = gradSdRectangle(localCoord, size, blendWidth);
      vec2 topLeftDelta = min(localCoord - vec2(radii.x), vec2(0.0));
      vec2 topRightDelta = vec2(
        max(localCoord.x - (size.x - radii.y), 0.0),
        min(localCoord.y - radii.y, 0.0)
      );
      vec2 bottomRightDelta = max(
        localCoord - vec2(size.x - radii.z, size.y - radii.z),
        vec2(0.0)
      );
      vec2 bottomLeftDelta = vec2(
        min(localCoord.x - radii.w, 0.0),
        max(localCoord.y - (size.y - radii.w), 0.0)
      );
      vec4 cornerWeights = vec4(
        smootherstep(clamp(length(topLeftDelta) / max(radii.x, 0.0001), 0.0, 1.0)),
        smootherstep(clamp(length(topRightDelta) / max(radii.y, 0.0001), 0.0, 1.0)),
        smootherstep(clamp(length(bottomRightDelta) / max(radii.z, 0.0001), 0.0, 1.0)),
        smootherstep(clamp(length(bottomLeftDelta) / max(radii.w, 0.0001), 0.0, 1.0))
      );
      vec2 cornerGradient = safeNormalize(
        safeNormalize(topLeftDelta, rectangleGradient) * cornerWeights.x +
          safeNormalize(topRightDelta, rectangleGradient) * cornerWeights.y +
          safeNormalize(bottomRightDelta, rectangleGradient) * cornerWeights.z +
          safeNormalize(bottomLeftDelta, rectangleGradient) * cornerWeights.w,
        rectangleGradient
      );
      float cornerWeight = max(
        max(cornerWeights.x, cornerWeights.y),
        max(cornerWeights.z, cornerWeights.w)
      );
      return mix(rectangleGradient, cornerGradient, cornerWeight);
    }"""

  private const val CORNER_WEIGHT_SUPPRESSION = """      // A corner's clamped delta spans its whole row and column. Where diagonal corner boxes
      // overlap, that reaches into the opposite corner's box, so the contribution fades out with
      // depth into that box, unless the corner owns the point: its first-order distance, from the
      // clamped delta that continues as its edge's distance past the box, is the larger. Both fade
      // over the blend width, as does the suppression itself with the overlap. Adjacent extents fit
      // along each edge, so at most one diagonal pair overlaps; shapes whose diagonal boxes are
      // disjoint keep every contribution.
      vec4 kept = vec4(1.0);
      float span = max(size.x, size.y);
      bool falling = radii.x + radii.z > span;
      if (falling || radii.y + radii.w > span) {
        float firstOwnership = smootherstep(
          (roundedCornerSd(falling ? topLeftDelta : topRightDelta, falling ? radii.x : radii.y, falling ? exponents.x : exponents.y) -
            roundedCornerSd(falling ? bottomRightDelta : bottomLeftDelta, falling ? radii.z : radii.w, falling ? exponents.z : exponents.w)) /
            blendWidth + 0.5
        );
        vec2 ownership = vec2(firstOwnership, 1.0 - firstOwnership);
        // Depth into each corner's opposite box: bottom-right, bottom-left, top-left, top-right.
        vec4 faded = reversedSmootherstep(vec4(
          min(localCoord.x - (size.x - radii.z), localCoord.y - (size.y - radii.z)),
          min(radii.w - localCoord.x, localCoord.y - (size.y - radii.w)),
          min(radii.x - localCoord.x, radii.x - localCoord.y),
          min(localCoord.x - (size.x - radii.y), radii.y - localCoord.y)
        ) / blendWidth);
        // Suppression grows with the overlap, so a radius animating across it changes nothing abruptly.
        float overlap = (falling ? radii.x + radii.z : radii.y + radii.w) - span;
        float strength = smootherstep(clamp(overlap / blendWidth, 0.0, 1.0));
        if (falling) {
          kept.xz = mix(vec2(1.0), max(faded.xz, ownership), strength);
        } else {
          kept.yw = mix(vec2(1.0), max(faded.yw, ownership), strength);
        }
      }
"""

  private fun continuousGradient(overlapping: Boolean): String = """vec2 gradSdRoundedRect(vec2 localCoord, vec2 size, vec4 radii, vec4 exponents, float blendWidth) {
      vec2 rectangleGradient = gradSdRectangle(localCoord, size, blendWidth);
      vec2 topLeftDelta = min(localCoord - vec2(radii.x), vec2(0.0));
      vec2 topRightDelta = vec2(
        max(localCoord.x - (size.x - radii.y), 0.0),
        min(localCoord.y - radii.y, 0.0)
      );
      vec2 bottomRightDelta = max(
        localCoord - vec2(size.x - radii.z, size.y - radii.z),
        vec2(0.0)
      );
      vec2 bottomLeftDelta = vec2(
        min(localCoord.x - radii.w, 0.0),
        max(localCoord.y - (size.y - radii.w), 0.0)
      );
${if (overlapping) CORNER_WEIGHT_SUPPRESSION else ""}      vec4 cornerWeights = ${if (overlapping) "kept * " else ""}vec4(
        smootherstep(clamp(cornerNorm(topLeftDelta, radii.x, exponents.x), 0.0, 1.0)),
        smootherstep(clamp(cornerNorm(topRightDelta, radii.y, exponents.y), 0.0, 1.0)),
        smootherstep(clamp(cornerNorm(bottomRightDelta, radii.z, exponents.z), 0.0, 1.0)),
        smootherstep(clamp(cornerNorm(bottomLeftDelta, radii.w, exponents.w), 0.0, 1.0))
      );
      vec2 cornerGradient = safeNormalize(
        safeNormalize(cornerNormal(topLeftDelta, exponents.x), rectangleGradient) * cornerWeights.x +
          safeNormalize(cornerNormal(topRightDelta, exponents.y), rectangleGradient) * cornerWeights.y +
          safeNormalize(cornerNormal(bottomRightDelta, exponents.z), rectangleGradient) * cornerWeights.z +
          safeNormalize(cornerNormal(bottomLeftDelta, exponents.w), rectangleGradient) * cornerWeights.w,
        rectangleGradient
      );
      float cornerWeight = max(
        max(cornerWeights.x, cornerWeights.y),
        max(cornerWeights.z, cornerWeights.w)
      );
      return mix(rectangleGradient, cornerGradient, cornerWeight);
    }"""

  private const val CIRCULAR_EDGE_REFRACTION_GRADIENT = """vec2 edgeRefractionGradient(vec2 localCoord, vec2 size, vec4 customRadii) {
      // The cap keeps the optical corner regions disjoint, allowing one analytic arc normal.
      vec4 radii = min(customRadii * 1.5, vec4(min(size.x, size.y) * 0.5));
      vec2 delta = vec2(0.0);
      bool corner = false;
      if (localCoord.x < radii.x && localCoord.y < radii.x) {
        delta = localCoord - vec2(radii.x);
        corner = true;
      } else if (localCoord.x > size.x - radii.y && localCoord.y < radii.y) {
        delta = localCoord - vec2(size.x - radii.y, radii.y);
        corner = true;
      } else if (localCoord.x > size.x - radii.z &&
          localCoord.y > size.y - radii.z) {
        delta = localCoord - vec2(size.x - radii.z, size.y - radii.z);
        corner = true;
      } else if (localCoord.x < radii.w && localCoord.y > size.y - radii.w) {
        delta = localCoord - vec2(radii.w, size.y - radii.w);
        corner = true;
      }
      float blendWidth = max(sampleStep * 0.5, 0.01);
      if (!corner) return gradSdRectangle(localCoord, size, blendWidth);
      float cornerDistance = length(delta);
      float axisDistance = min(abs(delta.x), abs(delta.y));
      if (axisDistance >= blendWidth) return delta / cornerDistance;
      // Join the straight-edge field at both corner axes, including their undefined arc centre.
      // Away from this one-sample transition the normal is the exact analytic radial direction.
      float cornerWeight = smootherstep(clamp(axisDistance / blendWidth, 0.0, 1.0));
      return mix(
        gradSdRectangle(localCoord, size, blendWidth),
        delta / max(cornerDistance, 0.0001),
        cornerWeight
      );
    }"""

  private const val CONTINUOUS_EDGE_REFRACTION_GRADIENT = """vec2 edgeRefractionGradient(vec2 localCoord, vec2 size, vec4 customRadii, vec4 exponents) {
      // The cap keeps the optical corner regions disjoint, allowing one analytic arc normal.
      vec4 widened = min(customRadii * 1.5, vec4(min(size.x, size.y) * 0.5));
      // Continuous corners already ease into their edges, so they use their own corner boxes.
      vec4 radii = vec4(
        exponents.x > 2.0 ? customRadii.x : widened.x,
        exponents.y > 2.0 ? customRadii.y : widened.y,
        exponents.z > 2.0 ? customRadii.z : widened.z,
        exponents.w > 2.0 ? customRadii.w : widened.w
      );
      vec2 delta = vec2(0.0);
      float exponent = 2.0;
      bool corner = false;
      if (localCoord.x < radii.x && localCoord.y < radii.x) {
        delta = localCoord - vec2(radii.x);
        exponent = exponents.x;
        corner = true;
      } else if (localCoord.x > size.x - radii.y && localCoord.y < radii.y) {
        delta = localCoord - vec2(size.x - radii.y, radii.y);
        exponent = exponents.y;
        corner = true;
      } else if (localCoord.x > size.x - radii.z &&
          localCoord.y > size.y - radii.z) {
        delta = localCoord - vec2(size.x - radii.z, size.y - radii.z);
        exponent = exponents.z;
        corner = true;
      } else if (localCoord.x < radii.w && localCoord.y > size.y - radii.w) {
        delta = localCoord - vec2(radii.w, size.y - radii.w);
        exponent = exponents.w;
        corner = true;
      }
      float blendWidth = max(sampleStep * 0.5, 0.01);
      if (!corner) return gradSdRectangle(localCoord, size, blendWidth);
      float cornerDistance = length(delta);
      float axisDistance = min(abs(delta.x), abs(delta.y));
      vec2 normal = exponent > 2.0
        ? safeNormalize(cornerNormal(delta, exponent), vec2(0.0))
        : delta / max(cornerDistance, 0.0001);
      if (axisDistance >= blendWidth) return normal;
      // Join the straight-edge field at both corner axes, including their undefined arc centre.
      // Away from this one-sample transition the normal is the exact analytic corner normal.
      float cornerWeight = smootherstep(clamp(axisDistance / blendWidth, 0.0, 1.0));
      return mix(
        gradSdRectangle(localCoord, size, blendWidth),
        normal,
        cornerWeight
      );
    }"""

  private const val OVERLAPPING_EDGE_REFRACTION_GRADIENT = """vec2 edgeCornerGradientOffset(vec4 corner, vec2 rectangle, float blendWidth) {
      float axisDistance = min(abs(corner.x), abs(corner.y));
      vec2 normal = safeNormalize(cornerNormal(corner.xy, corner.w), vec2(0.0));
      return (normal - rectangle) * smootherstep(axisDistance / blendWidth);
    }

    vec2 edgeRefractionGradient(vec2 localCoord, vec2 size, vec4 customRadii, vec4 exponents) {
      // Only geometric overlap changes how corner normals compete. Widened optical regions
      // keep the original first-corner precedence on disjoint members of a mixed field.
      float blendWidth = max(sampleStep * 0.5, 0.01);
      float overlap = max(customRadii.x + customRadii.z, customRadii.y + customRadii.w) - max(size.x, size.y);
      bool continuous = max(max(exponents.x, exponents.y), max(exponents.z, exponents.w)) > 2.0;
      float strength = continuous ? smootherstep(overlap / blendWidth) : 0.0;
      vec4 widened = min(customRadii * 1.5, vec4(min(size.x, size.y) * 0.5));
      vec4 opticalRadii = vec4(
        exponents.x > 2.0 ? customRadii.x : widened.x,
        exponents.y > 2.0 ? customRadii.y : widened.y,
        exponents.z > 2.0 ? customRadii.z : widened.z,
        exponents.w > 2.0 ? customRadii.w : widened.w
      );
      vec4 radii = mix(opticalRadii, customRadii, strength);
      vec2 rectangle = gradSdRectangle(localCoord, size, blendWidth);
      vec4 first = containingCorner(localCoord, size, radii, exponents, 0);
      if (first.z <= 0.0) return rectangle;
      vec2 firstOffset = edgeCornerGradientOffset(first, rectangle, blendWidth);
      if (strength <= 0.0) return rectangle + firstOffset;
      // Fade into the rectangle field when it bounds the shape or the corners tie.
      float rectangleSd = sdRectangle(localCoord, size);
      float ownershipWidth = blendWidth * 0.5;
      float firstSd = roundedCornerSd(first.xy, first.z, first.w);
      float otherSd = rectangleSd;
      vec2 secondOffset = vec2(0.0);
      vec4 second = containingCorner(localCoord, size, radii, exponents, 1);
      if (second.z > 0.0) {
        float secondSd = roundedCornerSd(second.xy, second.z, second.w);
        float secondWeight = smootherstep((secondSd - max(firstSd, rectangleSd)) / ownershipWidth);
        secondOffset = edgeCornerGradientOffset(second, rectangle, blendWidth) * secondWeight;
        otherSd = max(rectangleSd, secondSd);
      }
      float firstWeight = smootherstep((firstSd - otherSd) / ownershipWidth);
      return rectangle + firstOffset * mix(1.0, firstWeight, strength) + secondOffset * strength;
    }"""

  /**
   * The shared math of a continuous-curvature corner: kyant shapes' three cubic Bezier segments.
   * Each corner's normalized points arrive as four float4 blocks:
   * `(x0, x1, x2, x3)`, `(y3, x4, y4, x5)`, `(y5, x6, y6, y7)`, `(y8, y9, 0, 0)`, standing for
   * `(x0, 0)`, `(x1, 0)`, `(x2, 0)`, `(x3, y3)`, `(x4, y4)`, `(x5, y5)`, `(x6, y6)`, `(1, y7)`,
   * `(1, y8)`, `(1, y9)`. Requires `safeNormalize`.
   */
  private const val CURVATURE_CORNER_HELPERS = """    // Continuous-curvature corners are three cubic Bezier segments per corner, from its horizontal
    // edge to its vertical edge. A corner's normalized points fill four float4 blocks:
    // (x0, x1, x2, x3), (y3, x4, y4, x5), (y5, x6, y6, y7), (y8, y9, 0, 0), standing for
    // (x0, 0), (x1, 0), (x2, 0), (x3, y3), (x4, y4), (x5, y5), (x6, y6), (1, y7), (1, y8), (1, y9).
    vec2 curvaturePoint(vec2 a, vec2 b, vec2 c, vec2 d, float t) {
      float u = 1.0 - t;
      return u * u * u * a + 3.0 * u * u * t * b + 3.0 * u * t * t * c + t * t * t * d;
    }

    vec2 curvatureTangent(vec2 a, vec2 b, vec2 c, vec2 d, float t) {
      float u = 1.0 - t;
      return 3.0 * (u * u * (b - a) + 2.0 * u * t * (c - b) + t * t * (d - c));
    }

    vec2 curvatureSecondDerivative(vec2 a, vec2 b, vec2 c, vec2 d, float t) {
      return 6.0 * ((1.0 - t) * (c - 2.0 * b + a) + t * (d - 2.0 * c + b));
    }

    // The point (xy) and forward tangent (zw) of one cubic segment nearest to q: fixed Newton
    // steps on dot(B(t) - q, B'(t)) = 0 from the chord projection, compared with both endpoints.
    vec4 curvatureClosest(vec2 q, vec2 a, vec2 b, vec2 c, vec2 d) {
      vec2 chord = d - a;
      float t = clamp(dot(q - a, chord) / max(dot(chord, chord), 0.000001), 0.0, 1.0);
      for (int i = 0; i < 4; i++) {
        vec2 offset = curvaturePoint(a, b, c, d, t) - q;
        vec2 tangent = curvatureTangent(a, b, c, d, t);
        vec2 second = curvatureSecondDerivative(a, b, c, d, t);
        float value = dot(offset, tangent);
        float slope = dot(tangent, tangent) + dot(offset, second);
        t = clamp(t - value / max(slope, 0.000001), 0.0, 1.0);
      }
      vec2 point = curvaturePoint(a, b, c, d, t);
      vec2 tangent = curvatureTangent(a, b, c, d, t);
      float distance = dot(point - q, point - q);
      float startDistance = dot(a - q, a - q);
      if (startDistance < distance) {
        distance = startDistance;
        point = a;
        tangent = b - a;
      }
      float endDistance = dot(d - q, d - q);
      if (endDistance < distance) {
        point = d;
        tangent = d - c;
      }
      return vec4(point, tangent);
    }

    // Signed distance (x, negative inside) and outward normal (yz) of one continuous-curvature
    // corner in normalized coordinates q = ((r - u.x) / r, u.y / r), where u measures from the
    // corner's two edges. The curve runs clockwise around the shape, so the interior lies to its
    // right in y-down coordinates. The outward normal is the curve tangent rotated to face
    // outward, equal to sign * normalize(q - closest) away from the curve and exact on it.
    vec3 curvatureCorner(vec2 q, vec4 c0, vec4 c1, vec4 c2, vec4 c3) {
      vec2 p0 = vec2(c0.x, 0.0);
      vec2 p1 = vec2(c0.y, 0.0);
      vec2 p2 = vec2(c0.z, 0.0);
      vec2 p3 = vec2(c0.w, c1.x);
      vec2 p4 = vec2(c1.y, c1.z);
      vec2 p5 = vec2(c1.w, c2.x);
      vec2 p6 = vec2(c2.y, c2.z);
      vec2 p7 = vec2(1.0, c2.w);
      vec2 p8 = vec2(1.0, c3.x);
      vec2 p9 = vec2(1.0, c3.y);
      vec4 first = curvatureClosest(q, p0, p1, p2, p3);
      vec4 second = curvatureClosest(q, p3, p4, p5, p6);
      vec4 third = curvatureClosest(q, p6, p7, p8, p9);
      vec4 closest = first;
      float distance = dot(first.xy - q, first.xy - q);
      float secondDistance = dot(second.xy - q, second.xy - q);
      if (secondDistance < distance) {
        closest = second;
        distance = secondDistance;
      }
      float thirdDistance = dot(third.xy - q, third.xy - q);
      if (thirdDistance < distance) {
        closest = third;
      }
      vec2 offset = q - closest.xy;
      float curveDistance = length(offset);
      float side = closest.z * offset.y - closest.w * offset.x;
      float sign = side >= 0.0 ? -1.0 : 1.0;
      vec2 outward = safeNormalize(vec2(closest.w, -closest.z), vec2(0.0, -1.0));
      return vec3(sign * curveDistance, outward);
    }

"""

  /**
   * One corner of a single-surface curvature shape. The curve blocks are constant array
   * subscripts, which SkSL requires outside loop indices.
   */
  private class CurvatureCornerSpec(
    val u: String,
    val deltaMirror: String,
    val radius: String,
    val test: String,
    val blocks: List<String>,
  )

  private fun curvatureSingleCorners(coord: String, size: String, radii: String): List<CurvatureCornerSpec> = listOf(
    CurvatureCornerSpec(
      u = coord,
      deltaMirror = "vec2(1.0, 1.0)",
      radius = "$radii.x",
      test = "$coord.x < $radii.x * (1.0 - cornerCurves[0].x) && $coord.y < $radii.x * cornerCurves[3].y",
      blocks = listOf("cornerCurves[0]", "cornerCurves[1]", "cornerCurves[2]", "cornerCurves[3]"),
    ),
    CurvatureCornerSpec(
      u = "vec2($size.x - $coord.x, $coord.y)",
      deltaMirror = "vec2(-1.0, 1.0)",
      radius = "$radii.y",
      test = "$size.x - $coord.x < $radii.y * (1.0 - cornerCurves[4].x) && $coord.y < $radii.y * cornerCurves[7].y",
      blocks = listOf("cornerCurves[4]", "cornerCurves[5]", "cornerCurves[6]", "cornerCurves[7]"),
    ),
    CurvatureCornerSpec(
      u = "$size - $coord",
      deltaMirror = "vec2(-1.0, -1.0)",
      radius = "$radii.z",
      test = "$size.x - $coord.x < $radii.z * (1.0 - cornerCurves[8].x) && $size.y - $coord.y < $radii.z * cornerCurves[11].y",
      blocks = listOf("cornerCurves[8]", "cornerCurves[9]", "cornerCurves[10]", "cornerCurves[11]"),
    ),
    CurvatureCornerSpec(
      u = "vec2($coord.x, $size.y - $coord.y)",
      deltaMirror = "vec2(1.0, -1.0)",
      radius = "$radii.w",
      test = "$coord.x < $radii.w * (1.0 - cornerCurves[12].x) && $size.y - $coord.y < $radii.w * cornerCurves[15].y",
      blocks = listOf("cornerCurves[12]", "cornerCurves[13]", "cornerCurves[14]", "cornerCurves[15]"),
    ),
  )

  private fun curvatureCornerFieldCall(corner: CurvatureCornerSpec): String =
    "curvatureCornerField(${corner.u}, ${corner.deltaMirror}, ${corner.radius}, ${corner.blocks.joinToString(", ")})"

  private const val CURVATURE_CORNER_FIELD = """    // Signed distance (x) and outward normal (yz) of one continuous-curvature corner in material
    // pixels, from its edge distances `u`; `deltaMirror` maps u - radius to its local delta.
    vec3 curvatureCornerField(vec2 u, vec2 deltaMirror, float radius, vec4 c0, vec4 c1, vec4 c2, vec4 c3) {
      vec3 field = curvatureCorner(
        vec2((radius - u.x) / radius, u.y / radius),
        c0,
        c1,
        c2,
        c3
      );
      return vec3(field.x * radius, deltaMirror * vec2(-field.y, field.z));
    }
"""

  // Single surface: `cornerRadii` holds each corner's clamped radius and `cornerCurves` its
  // normalized Bezier corner. A corner's box is the quadrant bounded by its curve's end tangents:
  // u.x < radius * (1 - x0) and u.y < radius * y9, where u measures from the corner's two edges.
  private fun curvatureSdRoundedRect(overlapping: Boolean): String {
    val corners = curvatureSingleCorners("localCoord", "size", "radii")
    return CURVATURE_CORNER_HELPERS + CURVATURE_CORNER_FIELD + buildString {
      appendLine("    float sdRoundedRect(vec2 localCoord, vec2 size, vec4 radii) {")
      appendLine("      float sd = sdRectangle(localCoord, size);")
      corners.forEachIndexed { index, corner ->
        if (index > 0) {
          appendLine(if (overlapping) "      }" else "      } else if (${corner.radius} > 0.0 && ${corner.test}) {")
        } else {
          appendLine("      if (${corner.radius} > 0.0 && ${corner.test}) {")
        }
        if (index > 0 && overlapping) {
          appendLine("      if (${corner.radius} > 0.0 && ${corner.test}) {")
        }
        appendLine("        sd = max(sd, ${curvatureCornerFieldCall(corner)}.x);")
      }
      appendLine("      }")
      appendLine("      return sd;")
      append("    }")
    }
  }

  // The exact gradient of a single curvature silhouette: the owning corner's curve normal, or the
  // rectangle's blended edge gradient away from the corners.
  private fun curvatureGradientHelpers(): String {
    val corners = curvatureSingleCorners("localCoord", "size", "radii")
    val branches = buildString {
      corners.forEach { corner ->
        appendLine("      if (${corner.radius} > 0.0 && ${corner.test}) {")
        appendLine("        vec3 field = ${curvatureCornerFieldCall(corner)};")
        appendLine("        if (field.x > sd) {")
        appendLine("          sd = field.x;")
        appendLine("          gradient = safeNormalize(field.yz, gradient);")
        appendLine("        }")
        appendLine("      }")
      }
    }.trimEnd()
    return """vec2 curvatureGradient(vec2 localCoord, vec2 size, vec4 radii, float blendWidth) {
      float sd = sdRectangle(localCoord, size);
      vec2 gradient = gradSdRectangle(localCoord, size, blendWidth);
$branches
      return gradient;
    }

    vec2 gradSdRoundedRect(vec2 localCoord, vec2 size, vec4 radii, float blendWidth) {
      return curvatureGradient(localCoord, size, radii, blendWidth);
    }
"""
  }

  // Curvature corners carry their exact curve normals into refraction, never a circular
  // approximation; the curve is tangent to its edges, so the normal is continuous with them.
  private const val CURVATURE_EDGE_REFRACTION_GRADIENT = """vec2 edgeRefractionGradient(vec2 localCoord, vec2 size, vec4 radii) {
      return curvatureGradient(localCoord, size, radii, max(sampleStep * 0.5, 0.01));
    }"""

  private fun rectSurfaceHeightHelper(merged: Boolean, continuous: Boolean, curvature: Boolean): String = if (curvature && merged) {
    """float memberRectSurfaceHeight(int member, vec2 p, vec2 size, vec4 radii, float height, float weight) {
      if (weight >= 1.0) return surfaceHeightFromDistance(domeDistance(p, size, height), height);
      float sd = memberSdLocal(member, p, size, radii);
      return surfaceHeightFromDistance(opticalDistance(p, sd, weight, size, height), height);
    }"""
  } else {
    """float rectSurfaceHeight(vec2 p, vec2 size, vec4 radii, ${ifContinuous(continuous, "vec4 exponents, ")}float height, float weight) {
      if (weight >= 1.0) return surfaceHeightFromDistance(domeDistance(p, size, height), height);
      float sd = sdRoundedRect(p, size, radii${ifContinuous(continuous, ", exponents")});
      return surfaceHeightFromDistance(opticalDistance(p, sd, weight, size, height), height);
    }"""
  }

  private fun rectOpticalGradientHelper(merged: Boolean, continuous: Boolean, curvature: Boolean): String = if (curvature && merged) {
    """vec2 memberRectOpticalGradient(int member, vec2 p, vec2 size, vec4 radii, float height, float weight) {
      vec2 normalized = normalizedMaterialCoord(p, size);
      vec2 squared = normalized * normalized;
      vec2 dome = vec2(normalized.x * (1.0 - squared.y), normalized.y * (1.0 - squared.x));
      if (weight >= 1.0) return dome;
      vec2 boundary = memberGradSdRoundedRect(member, p, size, radii, max(height, 1.0));
      return mix(boundary, dome, weight);
    }"""
  } else {
    """vec2 rectOpticalGradient(vec2 p, vec2 size, vec4 radii, ${ifContinuous(continuous, "vec4 exponents, ")}float height, float weight) {
      vec2 normalized = normalizedMaterialCoord(p, size);
      vec2 squared = normalized * normalized;
      vec2 dome = vec2(normalized.x * (1.0 - squared.y), normalized.y * (1.0 - squared.x));
      if (weight >= 1.0) return dome;
      vec2 boundary = gradSdRoundedRect(p, size, radii, ${ifContinuous(continuous, "exponents, ")}max(height, 1.0));
      return mix(boundary, dome, weight);
    }"""
  }

  /**
   * The curve blocks of a merged member. SkSL only allows constant uniform array subscripts outside
   * loop indices, so each block picks its member with a short branch over constant subscripts.
   */
  private fun memberCurveAccessors(): String = buildString {
    for (slot in 0 until 16) {
      appendLine("    vec4 memberCurve$slot(int member) {")
      appendLine("      if (member == 0) return memberCornerCurves[$slot];")
      appendLine("      if (member == 1) return memberCornerCurves[${16 + slot}];")
      appendLine("      if (member == 2) return memberCornerCurves[${32 + slot}];")
      appendLine("      return memberCornerCurves[${48 + slot}];")
      appendLine("    }")
      appendLine()
    }
    for ((name, uniform) in listOf("memberKinds" to "memberCornerKinds", "memberExponents" to "memberCornerExponents")) {
      appendLine("    vec4 $name(int member) {")
      appendLine("      if (member == 0) return $uniform[0];")
      appendLine("      if (member == 1) return $uniform[1];")
      appendLine("      if (member == 2) return $uniform[2];")
      appendLine("      return $uniform[3];")
      appendLine("    }")
      appendLine()
    }
  }.trimEnd() + "\n"

  /**
   * Per-corner helpers of a merged curvature member, with their corner's curve blocks baked in as
   * constant subscripts. Corner kinds: `0` legacy circular arc (radius), `1` legacy continuous
   * superellipse (extent and exponent), `2` kyant's exact continuous-curvature corner (radius and
   * normalized Bezier corner).
   */
  private fun memberCornerHelpers(): String = buildString {
    for (corner in 0 until 4) {
      val blocks = (corner * 4 until corner * 4 + 4).map { "memberCurve$it(member)" }
      appendLine("    vec2 memberCornerExtent$corner(float radius, float kind, int member) {")
      appendLine("      if (kind > 1.5) {")
      appendLine("        return vec2(radius * (1.0 - ${blocks[0]}.x), radius * ${blocks[3]}.y);")
      appendLine("      }")
      appendLine("      return vec2(radius);")
      appendLine("    }")
      appendLine()
      appendLine("    bool memberCornerContains$corner(vec2 u, float radius, float kind, int member) {")
      appendLine("      if (radius <= 0.0) return false;")
      appendLine("      vec2 extent = memberCornerExtent$corner(radius, kind, member);")
      appendLine("      return u.x < extent.x && u.y < extent.y;")
      appendLine("    }")
      appendLine()
      appendLine("    float memberCornerDistance$corner(vec2 u, float radius, float exponent, float kind, int member) {")
      appendLine("      if (kind > 1.5) {")
      appendLine("        vec3 field = curvatureCorner(")
      appendLine("          vec2((radius - u.x) / max(radius, 0.0001), u.y / max(radius, 0.0001)),")
      appendLine("          ${blocks[0]},")
      appendLine("          ${blocks[1]},")
      appendLine("          ${blocks[2]},")
      appendLine("          ${blocks[3]}")
      appendLine("        );")
      appendLine("        return field.x * radius;")
      appendLine("      }")
      appendLine("      return roundedCornerSd(u - vec2(radius), radius, exponent);")
      appendLine("    }")
      appendLine()
      appendLine("    vec3 memberCornerField$corner(vec2 u, vec2 deltaMirror, float radius, float exponent, float kind, int member) {")
      appendLine("      if (kind > 1.5) {")
      appendLine("        vec3 field = curvatureCorner(")
      appendLine("          vec2((radius - u.x) / max(radius, 0.0001), u.y / max(radius, 0.0001)),")
      appendLine("          ${blocks[0]},")
      appendLine("          ${blocks[1]},")
      appendLine("          ${blocks[2]},")
      appendLine("          ${blocks[3]}")
      appendLine("        );")
      appendLine("        return vec3(field.x * radius, deltaMirror * vec2(-field.y, field.z));")
      appendLine("      }")
      appendLine("      vec2 delta = deltaMirror * (u - vec2(radius));")
      appendLine("      return vec3(roundedCornerSd(delta, radius, exponent), safeNormalize(cornerNormal(delta, exponent), vec2(0.0)));")
      appendLine("    }")
      appendLine()
    }
  }.trimEnd() + "\n"

  private fun cornerExpressions(coord: String, size: String): List<Pair<String, String>> = listOf(
    coord to "x",
    "vec2($size.x - $coord.x, $coord.y)" to "y",
    "$size - $coord" to "z",
    "vec2($coord.x, $size.y - $coord.y)" to "w",
  )

  private val CORNER_DELTA_MIRRORS = listOf(
    "vec2(1.0, 1.0)",
    "vec2(-1.0, 1.0)",
    "vec2(-1.0, -1.0)",
    "vec2(1.0, -1.0)",
  )

  /** The four corner branches of a member SDF: `else if` chains unless diagonal boxes may overlap. */
  private fun memberCornerSdBranches(
    member: String,
    coord: String,
    size: String,
    radii: String,
    kinds: String,
    exponents: String,
    overlapping: Boolean,
  ): String = buildString {
    cornerExpressions(coord, size).forEachIndexed { index, (u, suffix) ->
      val condition = "memberCornerContains$index($u, $radii.$suffix, $kinds.$suffix, $member)"
      when {
        index == 0 -> appendLine("      if ($condition) {")
        overlapping -> {
          appendLine("      }")
          appendLine("      if ($condition) {")
        }
        else -> appendLine("      } else if ($condition) {")
      }
      appendLine("        sd = max(sd, memberCornerDistance$index($u, $radii.$suffix, $exponents.$suffix, $kinds.$suffix, $member));")
    }
    append("      }")
  }

  /** The four corner branches of a member's signed distance and gradient field. */
  private fun memberCornerFieldBranches(
    member: String,
    coord: String,
    size: String,
    radii: String,
    kinds: String,
    exponents: String,
  ): String = buildString {
    cornerExpressions(coord, size).forEachIndexed { index, (u, suffix) ->
      appendLine("      if (memberCornerContains$index($u, $radii.$suffix, $kinds.$suffix, $member)) {")
      appendLine("        vec3 corner = memberCornerField$index($u, ${CORNER_DELTA_MIRRORS[index]}, $radii.$suffix, $exponents.$suffix, $kinds.$suffix, $member);")
      appendLine("        if (corner.x > sd) {")
      appendLine("          sd = corner.x;")
      appendLine("          gradient = safeNormalize(corner.yz, gradient);")
      appendLine("        }")
      appendLine("      }")
    }
  }.trimEnd()

  /** The four corner branches of a member's edge-refraction gradient. */
  private fun memberEdgeRefractionBranches(
    member: String,
    coord: String,
    size: String,
    radii: String,
    kinds: String,
    exponents: String,
  ): String = buildString {
    cornerExpressions(coord, size).forEachIndexed { index, (u, suffix) ->
      appendLine("      if (memberCornerContains$index($u, $radii.$suffix, $kinds.$suffix, $member)) {")
      appendLine("        if ($kinds.$suffix > 1.5) {")
      appendLine("          return safeNormalize(memberCornerField$index($u, ${CORNER_DELTA_MIRRORS[index]}, $radii.$suffix, $exponents.$suffix, $kinds.$suffix, $member).yz, rectangle);")
      appendLine("        }")
      appendLine("        return memberLegacyCornerGradient($u, ${CORNER_DELTA_MIRRORS[index]}, $radii.$suffix, $exponents.$suffix, rectangle, blendWidth, cap);")
      appendLine("      }")
    }
  }.trimEnd()

  /**
   * The merged field helpers for curvature corners: each member corner carries a kind so legacy
   * circular and superellipse corners can share a field with kyant's exact curvature corners.
   * Requires `sdRectangle`, `safeNormalize` and `curvatureCorner`.
   */
  private fun curvatureMergedFieldHelpers(overlapping: Boolean): String = """
    uniform float4 memberRects[4];
    uniform float4 memberLayoutRects[4];
    uniform float4 memberRadii[4];
    uniform float4 memberCornerCurves[64];
    uniform float4 memberCornerKinds[4];
    uniform float4 memberCornerExponents[4];
    uniform float memberSmoothing[4];
    // Declared as float because AGSL does not support int uniforms.
    uniform float memberCount;

""" + CONTINUOUS_CORNER_HELPERS + CURVATURE_CORNER_HELPERS + memberCurveAccessors() + memberCornerHelpers() + """
    float smoothMin(float a, float b, float k) {
      if (k <= 0.0) return min(a, b);
      float h = max(k - abs(a - b), 0.0) / k;
      return min(a, b) - h * h * k * 0.25;
    }

    float memberSdLocal(int member, vec2 localCoord, vec2 size, vec4 radii) {
      float sd = sdRectangle(localCoord, size);
      vec4 kinds = memberKinds(member);
      vec4 exponents = memberExponents(member);
      ${memberCornerSdBranches("member", "localCoord", "size", "radii", "kinds", "exponents", overlapping)}
      return sd;
    }

    float memberSd(int member, vec2 localCoord, float4 rect, vec4 radii) {
      return memberSdLocal(member, localCoord - rect.xy, rect.zw, radii);
    }

    float shapeSd(vec2 localCoord) {
      float d = memberSd(0, localCoord, memberRects[0], memberRadii[0]);
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        d = smoothMin(d, memberSd(i, localCoord, memberRects[i], memberRadii[i]), memberSmoothing[i]);
      }
      return d;
    }

    vec4 memberDistances(vec2 localCoord) {
      vec4 d = vec4(0.0);
      d[0] = memberSd(0, localCoord, memberRects[0], memberRadii[0]);
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        d[i] = memberSd(i, localCoord, memberRects[i], memberRadii[i]);
      }
      return d;
    }

    float shapeSdFromDistances(vec4 memberDistances) {
      float d = memberDistances[0];
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        d = smoothMin(d, memberDistances[i], memberSmoothing[i]);
      }
      return d;
    }

    // Each member's share of the smooth minimum, independent of member order: members within the
    // largest smoothing radius of the nearest one share it, and otherwise the nearest one wins.
    vec4 memberWeightsFromDistances(vec4 d) {
      float nearest = d[0];
      float k = 0.001;
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        nearest = min(nearest, d[i]);
        k = max(k, memberSmoothing[i]);
      }
      vec4 w = vec4(0.0);
      float total = 0.0;
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        float share = max(k - (d[i] - nearest), 0.0);
        w[i] = share * share;
        total += w[i];
      }
      return w / max(total, 0.000001);
    }

    vec4 memberWeights(vec2 localCoord) {
      return memberWeightsFromDistances(memberDistances(localCoord));
    }

    // Blends unpremultiplied colours in premultiplied space, so a transparent member fades out.
    vec4 blendMemberColors(vec4 w, vec4 c0, vec4 c1, vec4 c2, vec4 c3) {
      vec4 p = w.x * vec4(c0.rgb * c0.a, c0.a) + w.y * vec4(c1.rgb * c1.a, c1.a) +
        w.z * vec4(c2.rgb * c2.a, c2.a) + w.w * vec4(c3.rgb * c3.a, c3.a);
      return p.a > 0.0001 ? vec4(p.rgb / p.a, p.a) : vec4(0.0);
    }

    // The member with the largest share is the nearest one, as the shares fall with distance.
    float4 nearestMemberRect(vec4 w) {
      float4 rect = memberRects[0];
      float largest = w[0];
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        if (w[i] > largest) {
          largest = w[i];
          rect = memberRects[i];
        }
      }
      return rect;
    }
    """

  /**
   * The exact curvature silhouette injected into a circular-optics program, whose own corner
   * uniforms were renamed. Coverage, edge softness, member weights and the refraction landing read
   * these distances; the optics keep the circular radii.
   */
  private fun curvatureSilhouette(merged: Boolean): String = if (merged) {
    """
    uniform vec4 cornerRadii;
    uniform float4 memberRadii[4];
    uniform float4 memberCornerCurves[64];
    uniform float4 memberCornerKinds[4];
    uniform float4 memberCornerExponents[4];
${CONTINUOUS_CORNER_HELPERS}${CURVATURE_CORNER_HELPERS}${memberCurveAccessors()}${memberCornerHelpers()}
    float silhouetteMemberSd(int member, vec2 localCoord, vec2 size, vec4 radii) {
      float sd = sdRectangle(localCoord, size);
      vec4 kinds = memberKinds(member);
      vec4 exponents = memberExponents(member);
      ${memberCornerSdBranches("member", "localCoord", "size", "radii", "kinds", "exponents", overlapping = true)}
      return sd;
    }

    vec4 silhouetteMemberDistances(vec2 localCoord) {
      vec4 d = vec4(0.0);
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        d[i] = silhouetteMemberSd(i, localCoord - memberRects[i].xy, memberRects[i].zw, memberRadii[i]);
      }
      return d;
    }
    """
  } else {
    val corners = curvatureSingleCorners("localCoord", "size", "radii")
    val branches = buildString {
      corners.forEach { corner ->
        appendLine("      if (${corner.radius} > 0.0 && ${corner.test}) {")
        appendLine("        sd = max(sd, ${curvatureCornerFieldCall(corner)}.x);")
        appendLine("      }")
      }
    }.trimEnd()
    """
    uniform vec4 cornerRadii;
    uniform float4 cornerCurves[16];
${CURVATURE_CORNER_HELPERS}${CURVATURE_CORNER_FIELD}
    float silhouetteSd(vec2 localCoord, vec2 size, vec4 radii) {
      float sd = sdRectangle(localCoord, size);
$branches
      return sd;
    }
    """
  }

  /**
   * The merged curvature field's exact gradient. Requires `memberCornerField` and its siblings;
   * the standalone member gradients that need `gradSdRectangle` live in
   * [curvatureMemberStandaloneGradients].
   */
  private fun curvatureMemberGradientHelpers(): String = """    // A member's signed distance (z) and outward gradient (xy), following memberCornerDistance.
    vec3 memberSdGradient(int member, vec2 localCoord, vec4 rect, vec4 radii) {
      vec2 p = localCoord - rect.xy;
      vec2 size = rect.zw;
      vec2 q = p - size * 0.5;
      vec2 s = vec2(q.x < 0.0 ? -1.0 : 1.0, q.y < 0.0 ? -1.0 : 1.0);
      vec2 e = abs(q) - size * 0.5;
      vec3 result;
      if (max(e.x, e.y) > 0.0) {
        vec2 outside = max(e, vec2(0.0));
        float distance = length(outside);
        result = vec3(s * outside / max(distance, 0.0001), distance);
      } else {
        result = e.x > e.y ? vec3(s.x, 0.0, e.x) : vec3(0.0, s.y, e.y);
      }
      vec2 gradient = result.xy;
      float sd = result.z;
      vec4 kinds = memberKinds(member);
      vec4 exponents = memberExponents(member);
      ${memberCornerFieldBranches("member", "p", "size", "radii", "kinds", "exponents")}
      return vec3(gradient, sd);
    }

    // The smooth minimum blends its operands' gradients by the same share it blends their values.
    vec2 shapeGradient(vec2 localCoord) {
      vec3 field = memberSdGradient(0, localCoord, memberRects[0], memberRadii[0]);
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        // As in shapeSd, a member a smoothing radius beyond the field leaves it unchanged.
        if (sdRectangle(localCoord - memberRects[i].xy, memberRects[i].zw) >= field.z + max(memberSmoothing[i], 0.0)) continue;
        vec3 member = memberSdGradient(i, localCoord, memberRects[i], memberRadii[i]);
        float k = memberSmoothing[i];
        vec3 nearer = field.z < member.z ? field : member;
        if (k <= 0.0) {
          field = nearer;
          continue;
        }
        vec3 farther = field.z < member.z ? member : field;
        float h = max(k - abs(field.z - member.z), 0.0) / k;
        field = vec3(mix(nearer.xy, farther.xy, h * 0.5), nearer.z - h * h * k * 0.25);
      }
      return field.xy;
    }
"""

  /**
   * Standalone member gradients of a merged curvature field. Requires `gradSdRectangle`,
   * `memberCornerField` and its siblings.
   */
  private fun curvatureMemberStandaloneGradients(): String = """    vec2 memberGradSdRoundedRect(int member, vec2 localCoord, vec2 size, vec4 radii, float blendWidth) {
      vec2 gradient = gradSdRectangle(localCoord, size, blendWidth);
      float sd = sdRectangle(localCoord, size);
      vec4 kinds = memberKinds(member);
      vec4 exponents = memberExponents(member);
      ${memberCornerFieldBranches("member", "localCoord", "size", "radii", "kinds", "exponents")}
      return gradient;
    }

    // A legacy circular or superellipse corner's edge-refraction normal, blended onto the
    // rectangle gradient near its box's inner edges as the standalone legacy programs do.
    vec2 memberLegacyCornerGradient(vec2 u, vec2 deltaMirror, float radius, float exponent, vec2 rectangle, float blendWidth, float cap) {
      float opticalRadius = exponent > 2.0 ? radius : min(radius * 1.5, cap);
      vec2 delta = deltaMirror * (u - vec2(opticalRadius));
      float cornerDistance = length(delta);
      vec2 normal = exponent > 2.0
        ? safeNormalize(cornerNormal(delta, exponent), vec2(0.0))
        : delta / max(cornerDistance, 0.0001);
      float axisDistance = min(abs(delta.x), abs(delta.y));
      if (axisDistance >= blendWidth) return normal;
      float cornerWeight = smootherstep(clamp(axisDistance / blendWidth, 0.0, 1.0));
      return mix(rectangle, normal, cornerWeight);
    }

    vec2 memberEdgeRefractionGradient(int member, vec2 localCoord, vec2 size, vec4 radii) {
      float blendWidth = max(sampleStep * 0.5, 0.01);
      float cap = min(size.x, size.y) * 0.5;
      vec2 rectangle = gradSdRectangle(localCoord, size, blendWidth);
      vec4 kinds = memberKinds(member);
      vec4 exponents = memberExponents(member);
      ${memberEdgeRefractionBranches("member", "localCoord", "size", "radii", "kinds", "exponents")}
      return rectangle;
    }
"""

  /**
   * Past the refraction zone every surface profile is flat, so the four height samples of
   * `surfaceGradient` are equal and its result is exactly zero. Circular fields, including their
   * smooth union, are 1-Lipschitz, so each sample (at most `sampleStep` away) is still past the zone
   * when the centre is a pixel beyond it; the pixel absorbs rounding. Continuous corners use an
   * approximate distance without that bound, so they always sample (#1766).
   */
  private const val FLAT_INTERIOR_LIGHTING_GRADIENT = """
      if (fieldWeight <= 0.0 && -sd >= max(refractionHeight, 0.0001) + sampleStep + 1.0) return vec2(0.0);"""

  private fun mergedShapeHelpers(
    merged: Boolean,
    continuous: Boolean,
    tint: Boolean = false,
    overlapping: Boolean = false,
    curvature: Boolean = false,
  ): String = when {
    !merged -> ""
    tint -> MERGED_MEMBER_TINTS + mergedFieldHelpers(continuous, overlapping, curvature) + mergedOpticsHelpers(continuous, curvature)
    else -> mergedFieldHelpers(continuous, overlapping, curvature) + mergedOpticsHelpers(continuous, curvature)
  }

  private const val MERGED_MEMBER_TINTS = """
    layout(color) uniform vec4 memberTint0;
    layout(color) uniform vec4 memberTint1;
    layout(color) uniform vec4 memberTint2;
    layout(color) uniform vec4 memberTint3;
    """

  /**
   * Up to four rounded members joined by a polynomial smooth minimum (ADR-0013). The midpoint field
   * of two members is `gap / 2 - k / 4`, so `k = mergeDistancePx` bridges while the gap is under
   * half the merge distance. `memberSmoothing[i]` already fades to zero as member i overlaps an
   * earlier member.
   */
  private fun mergedFieldHelpers(continuous: Boolean, overlapping: Boolean = false, curvature: Boolean = false): String =
    if (curvature) {
      curvatureMergedFieldHelpers(overlapping)
    } else {
      """
    uniform float4 memberRects[4];
    uniform float4 memberLayoutRects[4];
    uniform float4 memberRadii[4];
${ifContinuous(continuous, "    uniform float4 memberCornerExponents[4];\n")}    uniform float memberSmoothing[4];
    // Declared as float because AGSL does not support int uniforms.
    uniform float memberCount;

    float smoothMin(float a, float b, float k) {
      if (k <= 0.0) return min(a, b);
      float h = max(k - abs(a - b), 0.0) / k;
      return min(a, b) - h * h * k * 0.25;
    }

    float memberSd(vec2 localCoord, float4 rect, float4 radii${ifContinuous(continuous, ", float4 exponents")}) {
      return sdRoundedRect(localCoord - rect.xy, rect.zw, radii${ifContinuous(continuous, ", exponents")});
    }

    float shapeSd(vec2 localCoord) {
      float d = memberSd(localCoord, memberRects[0], memberRadii[0]${ifContinuous(continuous, ", memberCornerExponents[0]")});
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;${if (continuous) "" else FAR_MEMBER_SKIP}
        d = smoothMin(d, memberSd(localCoord, memberRects[i], memberRadii[i]${ifContinuous(continuous, ", memberCornerExponents[i]")}), memberSmoothing[i]);
      }
      return d;
    }

    vec4 memberDistances(vec2 localCoord) {
      vec4 d = vec4(0.0);
      d[0] = memberSd(localCoord, memberRects[0], memberRadii[0]${ifContinuous(continuous, ", memberCornerExponents[0]")});
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        d[i] = memberSd(localCoord, memberRects[i], memberRadii[i]${ifContinuous(continuous, ", memberCornerExponents[i]")});
      }
      return d;
    }

    float shapeSdFromDistances(vec4 memberDistances) {
      float d = memberDistances[0];
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        d = smoothMin(d, memberDistances[i], memberSmoothing[i]);
      }
      return d;
    }

    // Each member's share of the smooth minimum, independent of member order: members within the
    // largest smoothing radius of the nearest one share it, and otherwise the nearest one wins.
    vec4 memberWeightsFromDistances(vec4 d) {
      float nearest = d[0];
      float k = 0.001;
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        nearest = min(nearest, d[i]);
        k = max(k, memberSmoothing[i]);
      }
      vec4 w = vec4(0.0);
      float total = 0.0;
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        float share = max(k - (d[i] - nearest), 0.0);
        w[i] = share * share;
        total += w[i];
      }
      return w / max(total, 0.000001);
    }

    vec4 memberWeights(vec2 localCoord) {
      return memberWeightsFromDistances(memberDistances(localCoord));
    }

    // Blends unpremultiplied colours in premultiplied space, so a transparent member fades out.
    vec4 blendMemberColors(vec4 w, vec4 c0, vec4 c1, vec4 c2, vec4 c3) {
      vec4 p = w.x * vec4(c0.rgb * c0.a, c0.a) + w.y * vec4(c1.rgb * c1.a, c1.a) +
        w.z * vec4(c2.rgb * c2.a, c2.a) + w.w * vec4(c3.rgb * c3.a, c3.a);
      return p.a > 0.0001 ? vec4(p.rgb / p.a, p.a) : vec4(0.0);
    }

    // The member with the largest share is the nearest one, as the shares fall with distance.
    float4 nearestMemberRect(vec4 w) {
      float4 rect = memberRects[0];
      float largest = w[0];
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        if (w[i] > largest) {
          largest = w[i];
          rect = memberRects[i];
        }
      }
      return rect;
    }
    """
    }

  /**
   * Each member's light, weighted by that member's share of the field, so a highlight stays on its
   * own member and blends across a bridge. Positions and radii are in material-local pixels.
   */
  private const val MERGED_LIGHTING_HELPERS = """
    uniform float2 memberLightPositions[4];
    uniform float memberLightRadii[4];
    uniform float memberLightIntensities[4];

    float memberLight(vec2 localCoord) {
      vec4 w = memberWeights(localCoord);
      float light = 0.0;
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        float normalized = distance(localCoord, memberLightPositions[i]) / max(memberLightRadii[i], 0.0001);
        light += w[i] * memberLightIntensities[i] * (1.0 - smootherstep(clamp(normalized, 0.0, 1.0)));
      }
      return light;
    }
    """

  /** Member-local optical response, weighted by field ownership and the existing radial falloff. */
  private const val MERGED_OPTICAL_HELPERS = """
    uniform float2 memberOpticalPositions[4];
    uniform float memberOpticalRadii[4];
    uniform float memberRefractionMultipliers[4];
    uniform float memberWhitePointDeltas[4];

    uniform float4 memberStandaloneWeights;

    vec2 mergedOpticalValues(vec2 localCoord, vec4 w) {
      float multiplierDelta = 0.0;
      float whitePointDelta = 0.0;
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        float normalized = distance(localCoord, memberOpticalPositions[i]) /
          max(memberOpticalRadii[i], 0.0001);
        float interactionWeight = 1.0 - smootherstep(clamp(normalized, 0.0, 1.0));
        float weight = w[i] * interactionWeight;
        multiplierDelta += weight * (memberRefractionMultipliers[i] - 1.0);
        whitePointDelta += weight * memberWhitePointDeltas[i];
      }
      return vec2(clamp(1.0 + multiplierDelta, 0.0, 2.0), whitePointDelta);
    }
    """

  private fun mergedOpticsHelpers(continuous: Boolean, curvature: Boolean = false): String = when {
    curvature -> curvatureMemberGradientHelpers() + MERGED_OPTICS_HELPERS
    continuous -> CENTRAL_DIFFERENCE_SHAPE_GRADIENT + MERGED_OPTICS_HELPERS
    else -> EXACT_SHAPE_GRADIENT + MERGED_OPTICS_HELPERS
  }

  private const val CENTRAL_DIFFERENCE_SHAPE_GRADIENT = """
    vec2 shapeGradientOver(vec2 localCoord, float step) {
      float delta = max(step, 0.0001);
      vec2 dx = vec2(delta, 0.0);
      vec2 dy = vec2(0.0, delta);
      return vec2(
        shapeSd(localCoord + dx) - shapeSd(localCoord - dx),
        shapeSd(localCoord + dy) - shapeSd(localCoord - dy)
      ) * (0.5 / delta);
    }

    vec2 shapeGradient(vec2 localCoord) {
      return shapeGradientOver(localCoord, sampleStep);
    }
"""

  /**
   * A circular field's gradient in one pass over its members, instead of four [shapeSd] samples:
   * each member's exact rounded-rectangle gradient, folded with the smooth minimum's own shares.
   */
  private const val EXACT_SHAPE_GRADIENT = """
    // Keeps the larger of result and a corner arc's distance, with that distance's gradient.
    vec3 withCorner(vec3 result, vec2 p, vec2 center, float radius) {
      float cornerDistance = length(p - center) - radius;
      return cornerDistance > result.z ? vec3(safeNormalize(p - center, result.xy), cornerDistance) : result;
    }

    // A member's signed distance (z) and its gradient (xy), following sdRoundedRect.
    vec3 memberSdGradient(vec2 localCoord, vec4 rect, vec4 radii) {
      vec2 p = localCoord - rect.xy;
      vec2 size = rect.zw;
      vec2 q = p - size * 0.5;
      vec2 s = vec2(q.x < 0.0 ? -1.0 : 1.0, q.y < 0.0 ? -1.0 : 1.0);
      vec2 e = abs(q) - size * 0.5;
      vec3 result;
      if (max(e.x, e.y) > 0.0) {
        vec2 outside = max(e, vec2(0.0));
        float distance = length(outside);
        result = vec3(s * outside / max(distance, 0.0001), distance);
      } else {
        result = e.x > e.y ? vec3(s.x, 0.0, e.x) : vec3(0.0, s.y, e.y);
      }
      // Diagonal corner boxes can overlap, so every applicable corner competes, as in sdRoundedRect.
      if (p.x < radii.x && p.y < radii.x) result = withCorner(result, p, vec2(radii.x), radii.x);
      if (p.x > size.x - radii.y && p.y < radii.y) result = withCorner(result, p, vec2(size.x - radii.y, radii.y), radii.y);
      if (p.x > size.x - radii.z && p.y > size.y - radii.z) result = withCorner(result, p, size - vec2(radii.z), radii.z);
      if (p.x < radii.w && p.y > size.y - radii.w) result = withCorner(result, p, vec2(radii.w, size.y - radii.w), radii.w);
      return result;
    }

    // The smooth minimum blends its operands' gradients by the same share it blends their values.
    vec2 shapeGradient(vec2 localCoord) {
      vec3 field = memberSdGradient(localCoord, memberRects[0], memberRadii[0]);
      for (int i = 1; i < 4; i++) {
        if (float(i) >= memberCount) break;
        // As in shapeSd, a member a smoothing radius beyond the field leaves it unchanged.
        if (sdRectangle(localCoord - memberRects[i].xy, memberRects[i].zw) >= field.z + max(memberSmoothing[i], 0.0)) continue;
        vec3 member = memberSdGradient(localCoord, memberRects[i], memberRadii[i]);
        float k = memberSmoothing[i];
        vec3 nearer = field.z < member.z ? field : member;
        if (k <= 0.0) {
          field = nearer;
          continue;
        }
        vec3 farther = field.z < member.z ? member : field;
        float h = max(k - abs(field.z - member.z), 0.0) / k;
        field = vec3(mix(nearer.xy, farther.xy, h * 0.5), nearer.z - h * h * k * 0.25);
      }
      return field.xy;
    }
"""

  private const val MERGED_OPTICS_HELPERS = """
    // Maps a field point back through each pressed member's press transform to its unpressed
    // layout point, weighted by member ownership, so a pressed member samples the content it would
    // sample drawn alone. An unpressed member maps every point to itself.
    vec2 mergedSampleOffset(vec2 localCoord, vec4 w) {
      vec2 offset = vec2(0.0);
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        vec4 rect = memberRects[i];
        vec4 layoutRect = memberLayoutRects[i];
        offset += w[i] * (layoutRect.xy + (localCoord - rect.xy) * (layoutRect.zw / max(rect.zw, vec2($MIN_GLASS_RENDER_VALUE_SKSL))) - localCoord);
      }
      return offset;
    }

    // Normalized by the member's half size, so the press transform leaves it unchanged.
    float memberCornerWeight(vec2 localCoord, vec4 w) {
      float4 member = nearestMemberRect(w);
      vec2 memberHalfSize = member.zw * 0.5;
      vec2 memberCentered = localCoord - member.xy - memberHalfSize;
      return abs(
        (memberCentered.x * memberCentered.y) / max(memberHalfSize.x * memberHalfSize.y, 0.001)
      );
    }

    // Each member caps displacement at half its own shortest side. Blending those caps by the
    // members' field weights keeps a large member's cap away from a small one, and stays
    // continuous across a bridge.
    float mergeMaxDisplacement(vec4 w) {
      float cap = 0.0;
      for (int i = 0; i < 4; i++) {
        if (float(i) >= memberCount) break;
        cap += w[i] * min(memberRects[i].z, memberRects[i].w) * 0.5;
      }
      return cap;
    }
    """

  private fun interactionUniforms(
    includeRefraction: Boolean,
    includeWhitePoint: Boolean,
    includeLighting: Boolean,
  ): String = """
    uniform float2 interactionPosition;
    uniform float interactionRadius;
    ${if (includeRefraction) "uniform float interactionRefractionMultiplier;" else ""}
    ${if (includeWhitePoint) "uniform float interactionWhitePointDelta;" else ""}
    ${if (includeLighting) "uniform float interactionLightingIntensity;" else ""}
  """

  private fun interactionFalloffHelper(): String = """
    float interactionFalloff(vec2 coord) {
      float normalized = distance(coord, interactionPosition) / max(interactionRadius, 0.0001);
      return 1.0 - smootherstep(clamp(normalized, 0.0, 1.0));
    }
  """
}

/** [EDGE_COVERAGE_OUTSET] as an SkSL literal. */
internal const val GLASS_EDGE_COVERAGE_OUTSET_SKSL = "2.0"

// Keep the same literal on every target and match MIN_GLASS_RENDER_VALUE.
private const val MIN_GLASS_RENDER_VALUE_SKSL = "1e-12"
