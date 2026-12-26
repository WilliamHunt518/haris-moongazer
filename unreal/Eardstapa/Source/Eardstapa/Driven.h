#pragma once

#include "CoreMinimal.h"
#include "Attitude.h"

/**
 * What a boat or a ground vehicle becomes while somebody drives it: an open rescue boat, 7 m long, or a pickup. In metres from the
 * water or the ground under its middle; X is forwards, Y to the right. There is nobody in them.
 */
namespace Driven
{
	/** Lights are those for the night. */
	void Outside(USceneComponent* Under, FAttitude::EKind Kind, TArray<TObjectPtr<USceneComponent>>& Lights);

	/** What the driver sees of it, round the eye, which is the middle of Under. The wheel turns about its own upward axis. */
	void Inside(USceneComponent* Under, FAttitude::EKind Kind, TObjectPtr<USceneComponent>& Wheel);

	/** Where the driver's eye is. The boat's is behind a console in the middle, the pickup's on the right. */
	FVector Eye(FAttitude::EKind Kind);

	/** Where the panel is, as FInstruments wants it. */
	FVector Panel(FAttitude::EKind Kind);
}
