#pragma once

#include "CoreMinimal.h"
#include "Parts.h"

class ACockpit;
class APlace;
class AVehicle;

/**
 * A small two-seat jet, 12 m long, for a pilot, and an uncrewed one of 8 m that flies beside it. In metres from the middle, where
 * HARIS has the vehicle; X is forwards, Y to the right. There is nobody in them.
 */
namespace Jet
{
	/** Lights are those for the night. */
	void Outside(USceneComponent* Under, TArray<TObjectPtr<USceneComponent>>& Lights);
	void Uncrewed(USceneComponent* Under, TArray<TObjectPtr<USceneComponent>>& Lights);

	/** What the pilot sees of it, round the eye, which is the middle of Under. */
	void Inside(USceneComponent* Under);

	inline const FVector Eye(2.5, 0, 1.0);
	inline const FVector Panel(0.84, 0, -0.34); // from the eye, as FInstruments wants it
	inline const FVector Camera(4.6, 0, -0.75);
	inline const FVector Nose(4.05, 0, 0);      // of the uncrewed one

	/** The glass above the panel: speed, height, heading, and lines at every 5 degrees above and below the horizon, that lie on the
	    world outside. */
	class FHeadUp
	{
	public:
		void Build(USceneComponent* Under);
		/** Every frame. Cockpit is as it is turned now. Does nothing when it was not built. */
		void Show(const AVehicle& Own, const APlace& Place, const AActor& Cockpit, double Dark);

	private:
		struct FRung
		{
			double Angle = 0;
			TArray<UStaticMeshComponent*> Bars;
			Parts::FFigures Number;
		};
		USceneComponent* Glass = nullptr;
		USceneComponent* Ladder = nullptr;
		TArray<FRung> Rungs;
		TArray<UStaticMeshComponent*> Going; // where it really goes
		Parts::FFigures Speed, Height, Heading;
		class UMaterialInstanceDynamic* Green = nullptr;
		double Fast = 0;
	};
}
